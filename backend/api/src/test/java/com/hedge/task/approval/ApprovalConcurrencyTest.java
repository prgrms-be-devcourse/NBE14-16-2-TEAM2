package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// 실제 MySQL의 잠금으로 확인. 취소, 새 제안, 허용 해제는 HEDGEV2-17, 21과 같은 순서로 잠그는 SQL로 대신함.
// 실제 SiteRevocationService와 겹치는 확인은 com.hedge.integration.ConcurrentFlowTest와 SiteRevocationLockTest
@Import(TestPorts.class)
class ApprovalConcurrencyTest extends ApprovalTestSupport {

    @Autowired
    TestPorts.FakeBrowser browser;

    private final ExecutorService threads = Executors.newFixedThreadPool(8);

    // performance_schema는 root만 읽을 수 있음. 테스트의 트랜잭션과 다른 연결을 씀
    private final JdbcTemplate monitor = new JdbcTemplate(
        new DriverManagerDataSource(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword()));

    @BeforeEach
    void proposePlan() {
        TestPorts.QUEUE_FAILS.set(false);
        browser.screen = form(SUBMIT);
        browser.submitted = false;
        propose(TASK, PLAN);
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("동시에 여러 번 승인해도 하나만 성공하고 큐에도 한 번만 등록")
    void approvesOnceConcurrently() throws Exception {
        List<Integer> codes = together(Collections.nCopies(6, () -> approveStatus(TASK)));
        assertThat(codes).containsOnlyOnce(202).filteredOn(code -> code != 202).hasSize(5).containsOnly(409);
        assertThat(queued()).isEqualTo(1);
    }

    @Test
    @DisplayName("승인이 기다리는 동안 새 제안으로 바뀌면 PLAN_OUTDATED")
    void seesPlanReplacedWhileWaiting() throws Exception {
        String body = approveWhile("tasks", () -> {
            jdbc.queryForList("SELECT id FROM tasks WHERE id = 35 FOR UPDATE");
        }, () -> {
            jdbc.update("UPDATE tasks SET status = 'PLANNING' WHERE id = 35");
            proposals.propose(TASK, version(TASK), PLAN);
        });
        assertThat(body).contains("PLAN_OUTDATED").contains("\"currentPlanVersion\":2");
        assertNotApproved();
    }

    @Test
    @DisplayName("승인이 기다리는 동안 취소되면 INVALID_STATE")
    void seesCancelWhileWaiting() throws Exception {
        String body = approveWhile("tasks", () -> {
            jdbc.queryForList("SELECT id FROM tasks WHERE id = 35 FOR UPDATE");
        }, () -> {
            jdbc.update("UPDATE tasks SET status = 'CANCELED', version = version + 1 WHERE id = 35");
            jdbc.update("UPDATE planned_actions SET status = 'CANCELED' WHERE task_id = 35");
        });
        assertThat(body).contains("INVALID_STATE").contains("CANCELED");
        assertNotApproved();
    }

    @Test
    @DisplayName("작업을 잠그지 않고 권한만 먼저 해제돼도 승인은 해제된 권한을 읽음")
    void seesRevokeWhileWaiting() throws Exception {
        String body = approveWhile("site_permissions",
            () -> jdbc.update("UPDATE site_permissions SET status = 'REVOKED' WHERE id = 51"), () -> { });
        assertThat(body).contains("INVALID_STATE");
        assertNotApproved();
    }

    @Test
    @DisplayName("해제가 먼저 작업을 잠그면 승인은 모두 기다렸다가 409. 승인과 큐 등록이 남지 않음")
    void rejectsApprovalsWhenRevokeGoesFirst() throws Exception {
        List<Long> tasks = proposeTasks();
        List<Future<MockHttpServletResponse>> approvals = readCommitted().execute(tx -> {
            revokeInTransaction();
            List<Future<MockHttpServletResponse>> waiting = submitApprovals(tasks);
            awaitWaiters(Set.of(connectionId()), "tasks", tasks.size());
            return waiting;
        });
        for (Future<MockHttpServletResponse> approval : approvals) {
            MockHttpServletResponse response = approval.get(20, TimeUnit.SECONDS);
            assertThat(response.getStatus()).isEqualTo(409);
            assertThat(response.getContentAsString()).contains("INVALID_STATE");
        }
        assertNotApproved();
        assertRevoked(tasks);
    }

    @Test
    @DisplayName("승인을 커밋한 뒤 해제하면 202로 등록한 승인도 취소됨")
    void cancelsCommittedApproval() throws Exception {
        assertThat(approveStatus(TASK)).isEqualTo(202);
        assertThat(planStatuses(TASK)).containsExactly("APPROVED");
        assertThat(taskStatus(TASK)).isEqualTo("APPROVED");
        assertThat(queued()).isEqualTo(1);

        revoke();
        assertRevoked(List.of(TASK));
        assertApprovedBefore(1);
    }

    @Test
    @DisplayName("승인이 먼저 작업을 잠그면 해제가 기다림. 승인은 모두 202이고, 이어서 해제가 모두 취소함")
    void revokeWaitsForApprovalsGoingFirst() throws Exception {
        List<Long> tasks = proposeTasks();
        List<Future<MockHttpServletResponse>> approvals = new ArrayList<>();
        // 권한 행을 잡아 두면 승인은 작업을 잠근 채 권한을 기다림. 그동안 해제를 시작해 작업에서 막히게 함
        Future<Integer> revocation = readCommitted().execute(tx -> {
            jdbc.queryForList("SELECT id FROM site_permissions WHERE id = 51 FOR UPDATE");
            approvals.addAll(submitApprovals(tasks));
            Set<Long> approving = awaitWaiters(Set.of(connectionId()), "site_permissions", tasks.size());
            Future<Integer> waiting = threads.submit(this::revoke);
            awaitWaiters(approving, "tasks", 1);
            return waiting;
        });
        for (Future<MockHttpServletResponse> approval : approvals) {
            assertThat(approval.get(20, TimeUnit.SECONDS).getStatus()).isEqualTo(202);
        }
        revocation.get(20, TimeUnit.SECONDS);
        assertRevoked(tasks);
        assertApprovedBefore(tasks.size());
    }

    // 어느 쪽이 먼저인지는 실행할 때마다 다르므로 응답의 종류를 요구하지 않음. 순서별 결과는 위의 세 테스트가 확인
    @Test
    @DisplayName("여러 작업의 승인과 허용 해제가 겹쳐도 교착이 없고, 해제한 뒤 남은 승인이 없음")
    void approvesAndRevokesWithoutDeadlock() throws Exception {
        long deadlocks = deadlocks();
        for (int round = 0; round < 15; round++) {
            long delay = round * 3L; // 겹치는 지점을 회차마다 다르게 함
            resetData();
            List<Long> tasks = proposeTasks();
            List<Callable<Integer>> calls = new ArrayList<>();
            tasks.reversed().forEach(task -> calls.add(() -> approveStatus(task)));
            calls.add(() -> {
                Thread.sleep(delay);
                return revoke();
            });
            // 교착이면 승인은 500, 해제는 예외
            List<Integer> codes = together(calls);
            assertThat(codes).isSubsetOf(202, 409, 0);
            assertRevoked(tasks);
            assertApprovedBefore(Collections.frequency(codes, 202)); // 409인 승인은 흔적이 없어야 함
        }
        assertThat(deadlocks()).as("InnoDB가 감지한 교착 횟수").isEqualTo(deadlocks);
    }

    // 작업 35~38번이 모두 승인을 기다리게 함. 35번의 제안이 이미 있으면 그대로 둠
    private List<Long> proposeTasks() {
        List<Long> tasks = LongStream.rangeClosed(35, 38).boxed().toList();
        tasks.stream().skip(1).forEach(this::insertTask);
        tasks.stream().filter(task -> planStatuses(task).isEmpty()).forEach(task -> propose(task, PLAN));
        return tasks;
    }

    private int revoke() {
        readCommitted().executeWithoutResult(tx -> revokeInTransaction());
        return 0;
    }

    // SiteRevocationService와 같은 순서: 작업을 ID 순서로 → 권한 → 제안. 실제 서비스와 달리 작업의 상태는 바꾸지 않음
    private void revokeInTransaction() {
        jdbc.queryForList("""
            SELECT id FROM tasks WHERE user_id = 1 AND status NOT IN ('COMPLETED', 'CANCELED') ORDER BY id FOR UPDATE
            """);
        jdbc.update("UPDATE site_permissions SET status = 'REVOKED' WHERE id = 51 AND status = 'ALLOWED'");
        jdbc.update("""
            UPDATE planned_actions SET status = 'CANCELED'
            WHERE site_permission_id = 51 AND status IN ('PENDING', 'APPROVED')
            """);
    }

    private TransactionTemplate readCommitted() {
        TransactionTemplate template = new TransactionTemplate(transaction.getTransactionManager());
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    // 권한이 해제됐고 승인을 기다리거나 승인된 제안이 없음
    private void assertRevoked(List<Long> tasks) {
        assertThat(jdbc.queryForObject("SELECT status FROM site_permissions WHERE id = 51", String.class))
            .isEqualTo("REVOKED");
        assertThat(tasks).allSatisfy(task -> assertThat(planStatuses(task)).containsExactly("CANCELED"));
    }

    // 해제하기 전에 승인된 제안의 수. 승인마다 큐에 한 번만 등록됨
    private void assertApprovedBefore(int count) {
        assertThat(number("SELECT COUNT(*) FROM planned_actions WHERE approved_at IS NOT NULL")).isEqualTo(count);
        assertThat(queued()).isEqualTo(count);
    }

    private long deadlocks() {
        return number("""
            SELECT `COUNT` FROM information_schema.innodb_metrics WHERE name = 'lock_deadlocks' AND status = 'enabled'
            """);
    }

    private List<Future<MockHttpServletResponse>> submitApprovals(List<Long> tasks) {
        return tasks.stream()
            .map(task -> threads.submit(() -> approve(USER, DEVICE, task, 1).andReturn().getResponse())).toList();
    }

    private int approveStatus(long taskId) throws Exception {
        return approve(USER, DEVICE, taskId, 1).andReturn().getResponse().getStatus();
    }

    // lock을 실행한 트랜잭션이 잠근 table에 승인이 막힌 것을 확인한 뒤 change를 실행하고 커밋. 승인의 응답 본문을 돌려줌
    private String approveWhile(String table, Runnable lock, Runnable change) throws Exception {
        Future<String> approval = transaction.execute(tx -> {
            lock.run();
            Future<String> waiting = threads.submit(() -> approve(1).andReturn().getResponse().getContentAsString());
            awaitWaiters(Set.of(connectionId()), table, 1);
            change.run();
            return waiting;
        });
        return approval.get(20, TimeUnit.SECONDS);
    }

    // 지금 트랜잭션이 쓰는 연결
    private long connectionId() {
        return number("SELECT CONNECTION_ID()");
    }

    // holders의 연결이 잠근 table의 행을 count개의 연결이 기다릴 때까지 확인하고 그 연결들을 돌려줌. 다른 잠금 대기는 세지 않음
    private Set<Long> awaitWaiters(Collection<Long> holders, String table, int count) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (true) {
            Set<Long> waiters = new HashSet<>();
            monitor.query("""
                SELECT waiter.processlist_id, holder.processlist_id
                FROM performance_schema.data_lock_waits w
                JOIN performance_schema.data_locks l ON l.engine_lock_id = w.requesting_engine_lock_id
                JOIN performance_schema.threads waiter ON waiter.thread_id = w.requesting_thread_id
                JOIN performance_schema.threads holder ON holder.thread_id = w.blocking_thread_id
                WHERE l.object_schema = DATABASE() AND l.object_name = ?
                """, row -> {
                if (holders.contains(row.getLong(2))) {
                    waiters.add(row.getLong(1));
                }
            }, table);
            if (waiters.size() == count) {
                return waiters;
            }
            assertThat(System.nanoTime()).as("%s을 기다리는 연결이 %d개여야 함: %s", table, count, waiters)
                .isLessThan(deadline);
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(20));
        }
    }

    private <T> List<T> together(List<Callable<T>> calls) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(calls.size());
        List<Future<T>> futures = calls.stream().map(call -> threads.submit(() -> {
            barrier.await(10, TimeUnit.SECONDS);
            return call.call();
        })).toList();
        List<T> results = new ArrayList<>();
        for (Future<T> future : futures) {
            results.add(future.get(20, TimeUnit.SECONDS));
        }
        return results;
    }
}
