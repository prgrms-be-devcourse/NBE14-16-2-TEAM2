package com.hedge.browser.permission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.hedge.common.error.BusinessException;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 해제가 작업 → 권한 → 제안 → 명령 순서로 잠그는지 실제 MySQL의 tasks, planned_actions, browser_commands로 확인.
 *
 * <p>취소는 실제 구현을 사용. 전달과 승인은 순서를 정확히 맞추려고 같은 잠금 순서를 따르는 SQL로 대신함.
 * 전달과 승인까지 실제 서비스로 겹치는 확인은 com.hedge.integration의 테스트.
 */
@Testcontainers
@SpringBootTest
class SiteRevocationLockTest {

    private static final String SITE = "https://example.com";
    private static final String OTHER_SITE = "https://other.example.com";

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        ObservedCanceller observedCanceller(@Qualifier("siteWorkCancelAdapter") SiteWorkCanceller canceller) {
            return new ObservedCanceller(canceller);
        }
    }

    // 실제 구현을 그대로 부르고, 잠근 때를 기록하거나 취소한 뒤에 실패시킴
    static class ObservedCanceller implements SiteWorkCanceller {

        private final SiteWorkCanceller canceller;

        volatile long tasksLockedAt; // 작업을 모두 잠근 때(System.nanoTime)
        volatile RuntimeException failure;

        ObservedCanceller(SiteWorkCanceller canceller) {
            this.canceller = canceller;
        }

        @Override
        public void lockTasks(long userId, long siteId, String siteOrigin) {
            canceller.lockTasks(userId, siteId, siteOrigin);
            tasksLockedAt = System.nanoTime();
        }

        @Override
        public boolean isExecuting(long userId, long siteId, String siteOrigin) {
            return canceller.isExecuting(userId, siteId, siteOrigin);
        }

        @Override
        public void cancelPending(long userId, long siteId, String siteOrigin) {
            canceller.cancelPending(userId, siteId, siteOrigin);
            if (failure != null) {
                throw failure;
            }
        }
    }

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    SitePermissionService permissionService;
    @Autowired
    SiteRevocationService revocationService;
    @Autowired
    ObservedCanceller canceller;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    JdbcTemplate jdbcTemplate;

    private final AtomicInteger commandNo = new AtomicInteger();

    TransactionTemplate transaction; // 명령 전달, 승인과 같은 READ_COMMITTED
    long userId;
    long siteId;

    @BeforeEach
    void setUp() {
        transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        canceller.failure = null;
        userId = insertUser();
        siteId = allow(userId, SITE);
    }

    @Test
    @DisplayName("해제하면 그 사용자의 그 사이트에서 아직 실행하지 않은 제안과 명령만 취소하고, 새 명령은 전달하지 않음")
    void cancelsPendingWorkOfSiteOnly() {
        long otherSiteId = allow(userId, OTHER_SITE);
        long waiting = insertTask(userId, "AWAITING_APPROVAL");
        long plan = insertPlan(waiting, siteId, "PENDING");
        long open = insertCommand(waiting, null, "OPEN", SITE, "PENDING");
        long running = insertTask(userId, "PLANNING");
        long sentRead = insertCommand(running, null, "READ", SITE, "SENT");
        long otherPlan = insertPlan(running, otherSiteId, "PENDING");
        long otherOpen = insertCommand(running, null, "OPEN", OTHER_SITE, "PENDING");
        long donePlan = insertPlan(insertTask(userId, "COMPLETED"), siteId, "DONE");
        long otherUser = insertUser();
        long othersTask = insertTask(otherUser, "AWAITING_APPROVAL");
        long othersPlan = insertPlan(othersTask, allow(otherUser, SITE), "PENDING");
        long othersOpen = insertCommand(othersTask, null, "OPEN", SITE, "PENDING");

        revocationService.revoke(userId, siteId);

        assertThat(siteStatus()).isEqualTo("REVOKED");
        assertThat(planStatus(plan)).isEqualTo("CANCELED");
        assertThat(command(open)).isEqualTo("CANCELED SITE_NOT_ALLOWED");
        assertThat(command(sentRead)).isEqualTo("SENT null"); // 이미 보낸 읽기는 되돌릴 수 없어 그대로 둠
        assertThat(planStatus(otherPlan)).isEqualTo("PENDING");
        assertThat(planStatus(donePlan)).isEqualTo("DONE");
        assertThat(planStatus(othersPlan)).isEqualTo("PENDING");
        assertThat(command(othersOpen)).isEqualTo("PENDING null");

        long late = insertCommand(running, null, "READ", SITE, "PENDING");
        assertThat(deliverAt(userId, running, late, SITE)).isNull();
        assertThat(deliverAt(userId, running, otherOpen, OTHER_SITE)).isNotNull();
        assertThat(deliverAt(otherUser, othersTask, othersOpen, SITE)).isNotNull();
    }

    // 계약 02는 해제한 뒤 결과 불명으로 표시하도록 하고 Notion 명세는 409로 거절하도록 해 팀 결정이 필요함. 그때까지의 동작
    @Test
    @DisplayName("보낸 쓰기의 결과를 모르면 409로 보류하고, 성공이나 실패로 바꾸지 않음")
    void holdsRevokeWhileWriteResultUnknown() {
        long task = insertTask(userId, "EXECUTING");
        long plan = insertPlan(task, siteId, "APPROVED");
        long sentInput = insertCommand(task, plan, "INPUT", SITE, "SENT");
        long nextInput = insertCommand(task, plan, "INPUT", SITE, "PENDING");

        assertThatThrownBy(() -> revocationService.revoke(userId, siteId))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SitePermissionErrorCode.EXECUTION_IN_PROGRESS));

        assertThat(siteStatus()).isEqualTo("ALLOWED");
        assertThat(planStatus(plan)).isEqualTo("APPROVED");
        assertThat(command(sentInput)).isEqualTo("SENT null");
        assertThat(command(nextInput)).isEqualTo("PENDING null");
        assertThat(jdbcTemplate.queryForMap("SELECT status, reconciliation_required FROM tasks WHERE id = ?", task))
            .isEqualTo(Map.of("status", "EXECUTING", "reconciliation_required", false));
    }

    @Test
    @DisplayName("취소하다 실패하면 해제와 먼저 취소한 제안까지 되돌림")
    void rollsBackPartialCancel() {
        long task = insertTask(userId, "AWAITING_APPROVAL");
        long plan = insertPlan(task, siteId, "PENDING");
        long open = insertCommand(task, null, "OPEN", SITE, "PENDING");
        canceller.failure = new IllegalStateException("cancel failed");

        assertThatThrownBy(() -> revocationService.revoke(userId, siteId)).isSameAs(canceller.failure);

        assertThat(siteStatus()).isEqualTo("ALLOWED");
        assertThat(planStatus(plan)).isEqualTo("PENDING");
        assertThat(command(open)).isEqualTo("PENDING null");
    }

    @Test
    @DisplayName("전달이 먼저 작업을 잠그면 해제가 기다림. 이미 보낸 명령은 그대로 두고 남은 명령만 취소")
    void revokeWaitsForDelivery() throws Exception {
        long task = insertTask(userId, "PLANNING");
        long first = insertCommand(task, null, "OPEN", SITE, "PENDING");
        long second = insertCommand(task, null, "READ", SITE, "PENDING");
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> revoke = transaction.execute(status -> {
                lockTask(task);
                assertThat(permissionService.findAllowedId(userId, SITE)).contains(siteId);
                Future<?> started = executor.submit(() -> revocationService.revoke(userId, siteId));
                assertBlocked(started);
                assertThat(markSent(first)).isTrue();
                return started;
            });
            revoke.get(20, TimeUnit.SECONDS);
        }
        assertThat(siteStatus()).isEqualTo("REVOKED");
        assertThat(command(first)).isEqualTo("SENT null");
        assertThat(command(second)).isEqualTo("CANCELED SITE_NOT_ALLOWED");
    }

    @Test
    @DisplayName("해제가 먼저 작업을 잠그면 전달이 기다렸다가 막힘")
    void deliveryWaitsForRevoke() throws Exception {
        long task = insertTask(userId, "PLANNING");
        long open = insertCommand(task, null, "OPEN", SITE, "PENDING");
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<Long> delivery = transaction.execute(status -> {
                revocationService.revoke(userId, siteId);
                Future<Long> started = executor.submit(() -> deliverAt(userId, task, open, SITE));
                assertBlocked(started);
                return started;
            });
            assertThat(delivery.get(20, TimeUnit.SECONDS)).isNull();
        }
        assertThat(command(open)).isEqualTo("CANCELED SITE_NOT_ALLOWED");
    }

    @Test
    @DisplayName("작업을 ID 역순으로 잠그는 요청과 만나면 MySQL이 한쪽을 실패시키고, 실패한 쪽은 아무것도 바꾸지 못함")
    void rollsBackDeadlockVictim() throws Exception {
        long first = insertTask(userId, "AWAITING_APPROVAL");
        long second = insertTask(userId, "AWAITING_APPROVAL");
        long plan = insertPlan(first, siteId, "PENDING");
        long open = insertCommand(second, null, "OPEN", SITE, "PENDING");
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            AtomicReference<Future<?>> revoke = new AtomicReference<>();
            Throwable reversed = catchThrowable(() -> transaction.executeWithoutResult(status -> {
                lockTask(second);
                revoke.set(executor.submit(() -> revocationService.revoke(userId, siteId)));
                assertBlocked(revoke.get()); // 해제는 first를 잠그고 second를 기다림
                lockTask(first);
            }));
            Throwable revoked = catchThrowable(() -> revoke.get().get(20, TimeUnit.SECONDS));

            if (reversed == null) {
                assertThat(revoked).hasCauseInstanceOf(PessimisticLockingFailureException.class);
                assertThat(siteStatus()).isEqualTo("ALLOWED");
                assertThat(planStatus(plan)).isEqualTo("PENDING");
                assertThat(command(open)).isEqualTo("PENDING null");
            } else {
                assertThat(reversed).isInstanceOf(PessimisticLockingFailureException.class);
                assertThat(revoked).isNull();
                assertThat(siteStatus()).isEqualTo("REVOKED");
                assertThat(planStatus(plan)).isEqualTo("CANCELED");
                assertThat(command(open)).isEqualTo("CANCELED SITE_NOT_ALLOWED");
            }
        }
    }

    @Test
    @DisplayName("순서를 지키는 전달, 승인과 동시에 해제해도 교착이 없고, 해제가 작업을 잠근 뒤에 전달되는 명령이 없음")
    void staysConsistentUnderRace() throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(4)) {
            for (int round = 0; round < 20; round++) {
                allow(userId, SITE);
                long first = insertTask(userId, "AWAITING_APPROVAL");
                long second = insertTask(userId, "PLANNING");
                long plan = insertPlan(first, siteId, "PENDING");
                long firstCommand = insertCommand(first, null, "READ", SITE, "PENDING");
                long secondCommand = insertCommand(second, null, "OPEN", SITE, "PENDING");
                CyclicBarrier start = new CyclicBarrier(4);
                Future<Long> firstSent = executor.submit(() -> {
                    start.await();
                    return deliverAt(userId, first, firstCommand, SITE);
                });
                Future<Long> secondSent = executor.submit(() -> {
                    start.await();
                    return deliverAt(userId, second, secondCommand, SITE);
                });
                Future<Boolean> approval = executor.submit(() -> {
                    start.await();
                    return approve(first, plan);
                });
                Future<?> revoke = executor.submit(() -> {
                    start.await();
                    revocationService.revoke(userId, siteId);
                    return null;
                });

                revoke.get(20, TimeUnit.SECONDS);
                approval.get(20, TimeUnit.SECONDS);
                assertThat(siteStatus()).isEqualTo("REVOKED");
                assertThat(planStatus(plan)).isEqualTo("CANCELED");
                for (Map.Entry<Long, Future<Long>> sent : Map.of(firstCommand, firstSent, secondCommand, secondSent).entrySet()) {
                    Long sentAt = sent.getValue().get(20, TimeUnit.SECONDS);
                    if (sentAt == null) {
                        assertThat(command(sent.getKey())).isEqualTo("CANCELED SITE_NOT_ALLOWED");
                    } else {
                        assertThat(command(sent.getKey())).isEqualTo("SENT null");
                        assertThat(sentAt).isLessThan(canceller.tasksLockedAt);
                    }
                }
                jdbcTemplate.update("UPDATE tasks SET status = 'COMPLETED' WHERE user_id = ?", userId);
            }
        }
    }

    // 18번의 claim과 같은 순서: 작업 → 권한(FOR SHARE) → 명령. 전달했으면 그때의 System.nanoTime, 아니면 null
    private Long deliverAt(long userId, long taskId, long commandId, String siteOrigin) {
        return transaction.execute(status -> {
            lockTask(taskId);
            return permissionService.findAllowedId(userId, siteOrigin).isPresent() && markSent(commandId)
                ? System.nanoTime() : null;
        });
    }

    // 19번의 승인과 같은 순서: 작업 → 권한(FOR SHARE) → 제안
    private boolean approve(long taskId, long planId) {
        return transaction.execute(status -> {
            lockTask(taskId);
            return permissionService.findAllowedId(userId, SITE).filter(id -> id == siteId).isPresent()
                && jdbcTemplate.update("""
                    UPDATE planned_actions SET status = 'APPROVED', approved_at = UTC_TIMESTAMP(6)
                    WHERE id = ? AND status = 'PENDING'
                    """, planId) == 1;
        });
    }

    private void lockTask(long taskId) {
        jdbcTemplate.queryForList("SELECT id FROM tasks WHERE id = ? FOR UPDATE", Long.class, taskId);
    }

    private boolean markSent(long commandId) {
        return jdbcTemplate.update("""
            UPDATE browser_commands SET status = 'SENT', sent_at = UTC_TIMESTAMP(6) WHERE id = ? AND status = 'PENDING'
            """, commandId) == 1;
    }

    private static void assertBlocked(Future<?> future) {
        assertThatThrownBy(() -> future.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
    }

    private long allow(long userId, String siteOrigin) {
        return transaction.execute(status -> {
            assertThat(permissionService.allow(userId, siteOrigin)).isTrue();
            return permissionService.findAllowedId(userId, siteOrigin).orElseThrow();
        });
    }

    private long insertUser() {
        return insert("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """, UUID.randomUUID() + "@hedge.test");
    }

    private long insertTask(long userId, String status) {
        return insert("""
            INSERT INTO tasks (user_id, type, source, status, created_at, updated_at)
            VALUES (?, 'CHAT', 'USER', ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """, userId, status);
    }

    private long insertPlan(long taskId, long siteId, String status) {
        return insert("""
            INSERT INTO planned_actions
                (task_id, site_permission_id, plan_version, target_url, title, input_values, status, created_at)
            VALUES (?, ?, 1, 'https://example.com/apply', '신청', '[]', ?, UTC_TIMESTAMP(6))
            """, taskId, siteId, status);
    }

    // 쓰기 명령은 제안이 있어야 저장됨
    private long insertCommand(long taskId, Long planId, String type, String siteOrigin, String status) {
        return insert("""
            INSERT INTO browser_commands
                (task_id, planned_action_id, command_no, type, is_write, payload, status, expires_at, sent_at, created_at)
            VALUES (?, ?, ?, ?, ?, JSON_OBJECT('siteOrigin', ?), ?, UTC_TIMESTAMP(6) + INTERVAL 30 SECOND,
                    IF(? = 'SENT', UTC_TIMESTAMP(6), NULL), UTC_TIMESTAMP(6))
            """, taskId, planId, commandNo.incrementAndGet(), type, planId != null, siteOrigin, status, status);
    }

    private long insert(String sql, Object... args) {
        KeyHolder keys = new GeneratedKeyHolder();
        jdbcTemplate.update(connection -> {
            PreparedStatement statement = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) {
                statement.setObject(i + 1, args[i]);
            }
            return statement;
        }, keys);
        return keys.getKey().longValue();
    }

    private String siteStatus() {
        return jdbcTemplate.queryForObject("SELECT status FROM site_permissions WHERE id = ?", String.class, siteId);
    }

    private String planStatus(long planId) {
        return jdbcTemplate.queryForObject("SELECT status FROM planned_actions WHERE id = ?", String.class, planId);
    }

    private String command(long commandId) {
        return jdbcTemplate.queryForObject(
            "SELECT CONCAT(status, ' ', COALESCE(error_code, 'null')) FROM browser_commands WHERE id = ?",
            String.class, commandId);
    }
}
