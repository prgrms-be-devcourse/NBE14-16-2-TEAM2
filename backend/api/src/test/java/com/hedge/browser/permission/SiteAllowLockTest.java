package com.hedge.browser.permission;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.hedge.browser.permission.SiteAccess.Decision;
import com.hedge.browser.permission.SiteLockProbe.LockFailures;
import com.hedge.browser.permission.SiteLockProbe.Monitor;
import com.hedge.browser.permission.SiteLockProbe.Role;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

/**
 * 사이트 허용의 잠금 순서(HEDGEV2-66). 다른 연결이 실제로 기다리는 것을 performance_schema에서 확인한 뒤에만 다음 단계로 넘김.
 * 제품의 호출자는 모두 READ COMMITTED지만 allow()가 격리 수준에 기대지 않는지 REPEATABLE READ에서도 확인함.
 *
 * <p>카드 답변, 워커, 명령, 승인과 겹치는 확인은 SiteAllowRaceApiTest와 SiteAllowApprovalTest.
 */
@Testcontainers
@SpringBootTest
@Import(SiteLockProbe.class)
class SiteAllowLockTest {

    private static final String SITE = "https://example.com";
    private static final String OTHER_SITE = "https://other.example.com";
    private static final int ROUNDS = 10;
    private static final String LONG_AGO = "2026-01-01 00:00:00.000000";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withTmpFs(Map.of("/var/lib/mysql", "rw"));

    @Autowired
    SitePermissionService permissionService;
    @Autowired
    SiteRevocationService revocationService;
    @Autowired
    SitePermissionRepository permissionRepository;
    @Autowired
    PlatformTransactionManager transactionManager;
    @Autowired
    JdbcTemplate jdbcTemplate;

    private final ExecutorService threads = Executors.newFixedThreadPool(4);

    Monitor monitor;
    LockFailures before;
    long userId;

    @BeforeEach
    void setUp() {
        monitor = new Monitor(MYSQL);
        before = monitor.failures();
        userId = insertUser();
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("처음 허용하려고 users를 잠근 사이 권한 행이 생기고 다른 요청이 그 행을 잠가도 교착되지 않음")
    void survivesRowCreatedWhileWaitingForUser(Isolation isolation) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            userId = insertUser();
            Role first = Role.pausedAfter("FIRST", "lockUser");
            Role stale = Role.pausedAfter("STALE", "lockUser");
            Role next = Role.running("NEXT");
            Future<Boolean> firstAllow = allow(first, isolation, SITE);
            first.awaitPaused();
            Future<Boolean> staleAllow = allow(stale, isolation, SITE);
            monitor.awaitWait(stale, first, "users");
            first.release();
            assertThat(get(firstAllow)).isTrue();
            stale.awaitPaused();
            assertThat(stale.firstResult("findId")).isEqualTo("Optional.empty");
            Map<String, Object> created = row();
            // 새 행을 본 요청은 행을 잠근 채, 답을 대화에 저장할 때처럼 users를 기다림
            Future<Boolean> nextAllow = submit(next, isolation, () -> {
                boolean allowed = permissionService.allow(userId, SITE);
                permissionRepository.lockUser(userId);
                return allowed;
            });
            monitor.awaitWait(next, stale, "users");
            stale.release();

            assertThat(get(staleAllow)).isTrue();
            assertThat(get(nextAllow)).isTrue();
            assertThat(row()).isEqualTo(created); // 행 하나, 처음 시각 그대로
            assertNoLockFailures();
        }
    }

    @ParameterizedTest
    @CsvSource({
        "READ_COMMITTED, ALLOWED", "READ_COMMITTED, REVOKED", "REPEATABLE_READ, ALLOWED", "REPEATABLE_READ, REVOKED"
    })
    @DisplayName("이미 있는 행을 허용하는 동안 명령이나 제안을 만드는 요청이 같은 행을 확인해도 교착되지 않음")
    void survivesShareWhileAllowing(Isolation isolation, String status) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            userId = insertUser();
            insertSite(SITE, status);
            Role allow = Role.pausedAfter("ALLOW", "lock");
            Role share = Role.running("SHARE");
            Future<Boolean> allowed = allow(allow, isolation, SITE);
            allow.awaitPaused();
            Future<Boolean> shared = share(share, isolation);
            monitor.awaitWait(share, allow, "site_permissions");
            allow.release();

            assertThat(get(allowed)).isTrue();
            assertThat(get(shared)).isTrue(); // 허용을 커밋한 뒤의 상태를 봄
            assertThat(row().get("status")).isEqualTo("ALLOWED");
            assertNoLockFailures();
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("공유 확인이 먼저면 허용이 기다리고, 그동안 확인한 쪽이 users를 잠가도 교착되지 않음")
    void allowWaitsForShare(Isolation isolation) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            userId = insertUser();
            insertSite(SITE, "ALLOWED");
            Role share = Role.pausedAfter("SHARE", "findAllowedIdForShare");
            Role allow = Role.running("ALLOW");
            Future<Boolean> shared = share(share, isolation);
            share.awaitPaused();
            Future<Boolean> allowed = allow(allow, isolation, SITE);
            monitor.awaitWait(allow, share, "site_permissions");
            share.release();

            assertThat(get(shared)).isTrue();
            assertThat(get(allowed)).isTrue();
            assertNoLockFailures();
        }
    }

    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("있는 행은 UNIQUE → PRIMARY 순서로 레코드만 잠그고 커밋까지 유지함. users는 그 뒤에 잠금")
    void locksUniqueKeyBeforePrimary(Isolation isolation) throws Exception {
        for (String status : List.of("ALLOWED", "REVOKED")) {
            userId = insertUser();
            insertSite(SITE, status);
            long siteId = (long) row().get("id");
            Role holder = Role.pausedAfter("PRIMARY_HOLDER", "findId");
            Role allow = Role.pausedBefore("ALLOW", "lockUser");
            Future<Boolean> held = submit(holder, isolation, () -> {
                jdbcTemplate.queryForList("SELECT id FROM site_permissions WHERE id = ? FOR UPDATE", siteId);
                return permissionRepository.findId(userId, SITE).isPresent();
            });
            holder.awaitPaused();
            Future<Boolean> allowed = submit(allow, isolation, () -> {
                permissionService.allow(userId, SITE);
                return permissionRepository.lockUser(userId).isPresent(); // 답을 대화에 저장할 때
            });

            assertThat(monitor.awaitWait(allow, holder, "site_permissions")).isEqualTo("PRIMARY");
            assertThat(monitor.locks(allow, "site_permissions")).containsExactlyInAnyOrder(
                "uk_site_permissions_user_site X,REC_NOT_GAP GRANTED", "PRIMARY X,REC_NOT_GAP WAITING");
            holder.release();
            get(held);
            allow.awaitPaused();
            assertThat(monitor.locks(allow, "site_permissions")).containsExactlyInAnyOrder(
                "uk_site_permissions_user_site X,REC_NOT_GAP GRANTED", "PRIMARY X,REC_NOT_GAP GRANTED");
            assertThat(monitor.locks(allow, "users")).isEmpty();
            allow.release();
            assertThat(get(allowed)).isTrue();
        }
        assertNoLockFailures();
    }

    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("트랜잭션이 먼저 읽은 상태가 예전 것이어도 그 뒤에 커밋된 상태를 기준으로 허용함")
    void usesLatestCommittedState(Isolation isolation) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            // 없음 → 다른 요청이 허용
            userId = insertUser();
            Map<String, Object> created = allowAfterChange(isolation, Decision.NEEDS_PERMISSION,
                () -> insertSite(SITE, "ALLOWED"));
            assertThat(row()).isEqualTo(created);

            // 허용 → 다른 요청이 해제. 다시 허용하면 같은 행의 시각이 바뀜
            Map<String, Object> revoked = allowAfterChange(isolation, Decision.ALLOWED,
                () -> revocationService.revoke(userId, siteId()));
            assertThat(revoked.get("status")).isEqualTo("REVOKED");
            assertThat(row().get("status")).isEqualTo("ALLOWED");
            assertThat(row().get("id")).isEqualTo(revoked.get("id"));
            assertThat(row().get("created_at")).isEqualTo(revoked.get("created_at"));
            assertThat(row().get("allowed_at")).isNotEqualTo(revoked.get("allowed_at")).isEqualTo(row().get("updated_at"));
            assertThat(row().get("revoked_at")).isNull();

            // 해제 → 다른 요청이 다시 허용. 먼저 허용한 시각을 유지
            revocationService.revoke(userId, siteId());
            Map<String, Object> reallowed = allowAfterChange(isolation, Decision.NEEDS_PERMISSION,
                () -> jdbcTemplate.update("""
                    UPDATE site_permissions SET status = 'ALLOWED', revoked_at = NULL, allowed_at = ? WHERE user_id = ?
                    """, LONG_AGO, userId));
            assertThat(row()).isEqualTo(reallowed);
        }
        assertNoLockFailures();
    }

    // 없는 행을 잠그는 조회로 다시 확인하면 REPEATABLE READ에서 두 사용자가 같은 틈을 잠가 서로의 INSERT를 막음
    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("인덱스에서 이웃한 두 사용자가 동시에 처음 허용해도 서로 기다리지 않음")
    void doesNotLockGapBetweenUsers(Isolation isolation) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            long left = insertUser();
            long right = insertUser();
            Role leftRole = Role.pausedBefore("LEFT", "allow");
            Role rightRole = Role.pausedBefore("RIGHT", "allow");
            Future<Boolean> leftAllow = submit(leftRole, isolation, () -> permissionService.allow(left, SITE));
            Future<Boolean> rightAllow = submit(rightRole, isolation, () -> permissionService.allow(right, SITE));
            leftRole.awaitPaused();
            rightRole.awaitPaused();
            assertThat(monitor.locks(leftRole, "site_permissions")).isEmpty();
            assertThat(monitor.locks(rightRole, "site_permissions")).isEmpty();
            leftRole.release();
            assertThat(get(leftAllow)).isTrue(); // 상대가 커밋하기 전에 끝나야 함
            rightRole.release();
            assertThat(get(rightAllow)).isTrue();
        }
        assertNoLockFailures();
    }

    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("같은 사용자가 다른 사이트를 동시에 허용하면 users에서 한 줄로 서고 둘 다 저장됨")
    void allowsOtherSiteInTurn(Isolation isolation) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            userId = insertUser();
            Role first = Role.pausedAfter("FIRST", "lockUser");
            Role second = Role.running("SECOND");
            Future<Boolean> firstAllow = allow(first, isolation, SITE);
            first.awaitPaused();
            Future<Boolean> secondAllow = allow(second, isolation, OTHER_SITE);
            monitor.awaitWait(second, first, "users");
            first.release();

            assertThat(get(firstAllow)).isTrue();
            assertThat(get(secondAllow)).isTrue();
            assertThat(countRows()).isEqualTo(2);
        }
        assertNoLockFailures();
    }

    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("먼저 허용한 요청이 취소되면 기다리던 요청이 새로 저장함")
    void insertsAfterFirstRollsBack(Isolation isolation) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            userId = insertUser();
            Role first = Role.pausedAfter("FIRST", "allow");
            Role second = Role.running("SECOND");
            Future<Boolean> firstAllow = submit(first, isolation, () -> {
                permissionService.allow(userId, SITE);
                throw new IllegalStateException("저장한 뒤 실패");
            });
            first.awaitPaused();
            Future<Boolean> secondAllow = allow(second, isolation, SITE);
            monitor.awaitWait(second, first, "users");
            first.release();

            assertThat(catchThrowable(() -> get(firstAllow))).hasRootCauseMessage("저장한 뒤 실패");
            assertThat(get(secondAllow)).isTrue();
            assertThat(countRows()).isEqualTo(1);
        }
        assertNoLockFailures();
    }

    // 작업을 잠근 카드 답변에서는 생기지 않음. 해제가 그 작업을 먼저 잠그려고 기다림(SiteAllowRaceApiTest)
    @ParameterizedTest
    @EnumSource(names = {"READ_COMMITTED", "REPEATABLE_READ"})
    @DisplayName("처음 허용하는 사이 다른 요청이 허용하고 해제까지 끝냈으면 되살리지 않고 모두 취소함. 새로 허용하면 저장됨")
    void doesNotReviveSiteRevokedMeanwhile(Isolation isolation) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            userId = insertUser();
            Role first = Role.pausedAfter("FIRST", "lockUser");
            Role stale = Role.pausedAfter("STALE", "lockUser");
            Future<Boolean> firstAllow = allow(first, isolation, SITE);
            first.awaitPaused();
            AtomicLong savedTogether = new AtomicLong(); // 허용과 같은 트랜잭션에서 저장한 행
            Future<Boolean> staleAllow = submit(stale, isolation, () -> {
                savedTogether.set(insertUser());
                return permissionService.allow(userId, SITE);
            });
            monitor.awaitWait(stale, first, "users");
            first.release();
            get(firstAllow);
            stale.awaitPaused();
            revocationService.revoke(userId, siteId());
            Map<String, Object> revoked = row();
            stale.release();

            Throwable failure = catchThrowable(() -> get(staleAllow));
            assertThat(failure).isInstanceOf(ExecutionException.class);
            assertThat(SiteLockProbe.sqlErrorCode(failure)).isZero(); // 교착이나 시간 초과가 아님
            assertThat(row()).isEqualTo(revoked);
            assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM users WHERE id = ?", Integer.class, savedTogether.get())).isZero();

            assertThat(get(allow(Role.running("FRESH"), isolation, SITE))).isTrue();
            assertThat(row().get("status")).isEqualTo("ALLOWED");
            assertThat(countRows()).isEqualTo(1);
        }
        assertNoLockFailures();
    }

    // 트랜잭션이 먼저 상태를 읽고, 다른 요청이 change를 커밋한 뒤 허용함. change 직후의 행을 돌려줌
    private Map<String, Object> allowAfterChange(Isolation isolation, Decision seen, Runnable change) throws Exception {
        return get(submit(Role.running("ALLOW"), isolation, () -> {
            assertThat(permissionService.check(userId, SITE).decision()).isEqualTo(seen);
            Map<String, Object> changed = threads.submit(() -> {
                change.run();
                return row();
            }).get(20, TimeUnit.SECONDS);
            assertThat(permissionService.allow(userId, SITE)).isTrue();
            return changed;
        }));
    }

    private Future<Boolean> allow(Role role, Isolation isolation, String site) {
        return submit(role, isolation, () -> permissionService.allow(userId, site));
    }

    // 제안을 저장할 때와 같은 순서: 권한(FOR SHARE) → users
    private Future<Boolean> share(Role role, Isolation isolation) {
        return submit(role, isolation, () -> {
            boolean allowed = permissionService.findAllowedId(userId, SITE).isPresent();
            permissionRepository.lockUser(userId);
            return allowed;
        });
    }

    private <T> Future<T> submit(Role role, Isolation isolation, Callable<T> body) {
        TransactionTemplate transaction = new TransactionTemplate(transactionManager);
        transaction.setIsolationLevel(isolation.value());
        return SiteLockProbe.submit(threads, role, () -> transaction.execute(status -> {
            try {
                return body.call();
            } catch (RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }));
    }

    private static <T> T get(Future<T> future) throws Exception {
        return future.get(20, TimeUnit.SECONDS);
    }

    private void assertNoLockFailures() {
        assertThat(monitor.failures()).as("InnoDB의 교착과 잠금 시간 초과").isEqualTo(before);
    }

    private long insertUser() {
        String email = UUID.randomUUID() + "@hedge.test";
        jdbcTemplate.update("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """, email);
        return jdbcTemplate.queryForObject("SELECT id FROM users WHERE email = ?", Long.class, email);
    }

    private void insertSite(String site, String status) {
        jdbcTemplate.update("""
            INSERT INTO site_permissions (user_id, site_origin, status, allowed_at, revoked_at, created_at, updated_at)
            VALUES (?, ?, ?, ?, IF(? = 'REVOKED', ?, NULL), ?, ?)
            """, userId, site, status, LONG_AGO, status, LONG_AGO, LONG_AGO, LONG_AGO);
    }

    private Map<String, Object> row() {
        return jdbcTemplate.queryForMap("SELECT * FROM site_permissions WHERE user_id = ?", userId);
    }

    private long siteId() {
        return (long) row().get("id");
    }

    private int countRows() {
        return jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM site_permissions WHERE user_id = ?", Integer.class, userId);
    }
}
