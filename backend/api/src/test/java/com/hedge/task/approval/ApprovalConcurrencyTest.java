package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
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
import java.util.stream.LongStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// 실제 MySQL의 잠금으로 확인. 취소, 새 제안, 허용 해제는 HEDGEV2-17, 21과 같은 순서로 잠그는 SQL로 대신함
@Import(TestPorts.class)
class ApprovalConcurrencyTest extends ApprovalTestSupport {

    @Autowired
    TestPorts.FakeBrowser browser;

    private final ExecutorService threads = Executors.newFixedThreadPool(8);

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
        String body = approveWhile(() -> {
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
        String body = approveWhile(() -> jdbc.queryForList("SELECT id FROM tasks WHERE id = 35 FOR UPDATE"), () -> {
            jdbc.update("UPDATE tasks SET status = 'CANCELED', version = version + 1 WHERE id = 35");
            jdbc.update("UPDATE planned_actions SET status = 'CANCELED' WHERE task_id = 35");
        });
        assertThat(body).contains("INVALID_STATE").contains("CANCELED");
        assertNotApproved();
    }

    @Test
    @DisplayName("작업을 잠그지 않고 권한만 먼저 해제돼도 승인은 해제된 권한을 읽음")
    void seesRevokeWhileWaiting() throws Exception {
        String body = approveWhile(
            () -> jdbc.update("UPDATE site_permissions SET status = 'REVOKED' WHERE id = 51"), () -> { });
        assertThat(body).contains("INVALID_STATE");
        assertNotApproved();
    }

    @Test
    @DisplayName("여러 작업의 승인과 허용 해제가 겹쳐도 교착이 없고, 해제한 뒤 남은 승인이 없음")
    void approvesAndRevokesWithoutDeadlock() throws Exception {
        Set<Integer> seen = new HashSet<>();
        for (int round = 0; round < 15; round++) {
            long delay = round * 3L; // 해제가 먼저인 경우와 승인이 먼저인 경우가 모두 나오게 함
            resetData();
            List<Long> tasks = LongStream.rangeClosed(35, 38).boxed().toList();
            tasks.stream().skip(1).forEach(this::insertTask);
            tasks.forEach(task -> propose(task, PLAN));
            List<Callable<Integer>> calls = new ArrayList<>();
            tasks.reversed().forEach(task -> calls.add(() -> approveStatus(task)));
            calls.add(() -> {
                Thread.sleep(delay);
                return revoke();
            });
            // 교착이면 승인은 500, 해제는 예외
            List<Integer> codes = together(calls);
            assertThat(codes).isSubsetOf(202, 409, 0);
            seen.addAll(codes);
            assertThat(number("SELECT COUNT(*) FROM planned_actions WHERE status IN ('PENDING', 'APPROVED')")).isZero();
        }
        assertThat(seen).contains(202, 409);
    }

    // SiteRevocationService와 같은 순서: 작업을 ID 순서로 → 권한 → 제안
    private int revoke() {
        TransactionTemplate readCommitted = new TransactionTemplate(transaction.getTransactionManager());
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        readCommitted.executeWithoutResult(tx -> {
            jdbc.queryForList("""
                SELECT id FROM tasks WHERE user_id = 1 AND status NOT IN ('COMPLETED', 'CANCELED') ORDER BY id FOR UPDATE
                """);
            jdbc.update("UPDATE site_permissions SET status = 'REVOKED' WHERE id = 51 AND status = 'ALLOWED'");
            jdbc.update("""
                UPDATE planned_actions SET status = 'CANCELED'
                WHERE site_permission_id = 51 AND status IN ('PENDING', 'APPROVED')
                """);
        });
        return 0;
    }

    private int approveStatus(long taskId) throws Exception {
        return approve(USER, DEVICE, taskId, 1).andReturn().getResponse().getStatus();
    }

    // lock을 실행한 트랜잭션에 승인이 막힌 것을 확인한 뒤 change를 실행하고 커밋. 승인의 응답 본문을 돌려줌
    private String approveWhile(Runnable lock, Runnable change) throws Exception {
        Future<String> approval = transaction.execute(tx -> {
            lock.run();
            Future<String> waiting = threads.submit(() -> approve(1).andReturn().getResponse().getContentAsString());
            try {
                awaitLockWait();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            change.run();
            return waiting;
        });
        return approval.get(20, TimeUnit.SECONDS);
    }

    private void awaitLockWait() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (number("SELECT COUNT(*) FROM information_schema.innodb_trx WHERE trx_state = 'LOCK WAIT'") == 0) {
            assertThat(System.nanoTime()).as("승인이 잠금을 기다려야 함").isLessThan(deadline);
            Thread.sleep(150); // 0.1초 안에 다시 읽으면 InnoDB가 이전 결과를 돌려줌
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
