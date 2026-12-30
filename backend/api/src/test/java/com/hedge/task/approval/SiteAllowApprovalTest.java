package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.hedge.browser.permission.SiteLockProbe;
import com.hedge.browser.permission.SiteLockProbe.LockFailures;
import com.hedge.browser.permission.SiteLockProbe.Monitor;
import com.hedge.browser.permission.SiteLockProbe.Role;
import com.hedge.task.approval.PlanProposalService.Outcome;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

// 사이트 허용 카드의 답이 제안 저장, 승인과 겹쳐도 교착되지 않는지 실제 서비스로 확인(HEDGEV2-66). 화면만 테스트가 정함
@Import({TestPorts.class, SiteLockProbe.class})
class SiteAllowApprovalTest extends ApprovalTestSupport {

    private static final int ROUNDS = 10;
    private static final long OTHER_DEVICE = 12;
    private static final long ANSWERED = 36;
    private static final long FIRST = 37;

    @Autowired
    TestPorts.FakeBrowser browser;

    private final ExecutorService threads = Executors.newFixedThreadPool(4);

    Monitor monitor;
    LockFailures before;

    @BeforeEach
    void setUp() {
        TestPorts.QUEUE_FAILS.set(false);
        browser.screen = form(SUBMIT);
        browser.submitted = false;
        monitor = new Monitor(MYSQL);
        before = monitor.failures();
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("답이 권한 행을 잠근 동안 제안을 저장해도 둘 다 성공함")
    void answerAgainstProposal() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            resetData();
            insertCardTask(ANSWERED, OTHER_DEVICE);
            Role answer = Role.pausedAfter("ANSWER", "lock");
            Role propose = Role.running("PROPOSE");
            Future<Integer> answering = allow(answer, OTHER_DEVICE, ANSWERED);
            answer.awaitPaused();
            Future<Outcome> proposing = proposeAs(propose);
            monitor.awaitWait(propose, answer, "site_permissions");
            answer.release();

            assertThat(get(answering)).isEqualTo(202);
            assertThat(get(proposing)).isEqualTo(Outcome.SAVED);
            assertThat(planStatuses(TASK)).containsExactly("PENDING");
            assertNoLockFailures();
        }
    }

    @Test
    @DisplayName("행이 없다고 읽은 답이 users를 잠근 동안, 새로 생긴 행을 확인한 제안이 users를 기다려도 둘 다 성공함")
    void staleFirstAnswerAgainstProposal() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            resetData();
            jdbc.update("DELETE FROM site_permissions");
            insertCardTask(FIRST, DEVICE);
            insertCardTask(ANSWERED, OTHER_DEVICE);
            Role first = Role.pausedAfter("FIRST", "lockUser");
            Role stale = Role.pausedAfter("STALE", "lockUser");
            Role propose = Role.running("PROPOSE");
            Future<Integer> firstAnswer = allow(first, DEVICE, FIRST);
            first.awaitPaused();
            Future<Integer> staleAnswer = allow(stale, OTHER_DEVICE, ANSWERED);
            monitor.awaitWait(stale, first, "users");
            first.release();
            assertThat(get(firstAnswer)).isEqualTo(202);
            stale.awaitPaused();
            assertThat(stale.firstResult("findId")).isEqualTo("Optional.empty");
            Future<Outcome> proposing = proposeAs(propose);
            monitor.awaitWait(propose, stale, "users");
            stale.release();

            assertThat(get(staleAnswer)).isEqualTo(202);
            assertThat(get(proposing)).isEqualTo(Outcome.SAVED);
            assertThat(number("SELECT COUNT(*) FROM site_permissions")).isEqualTo(1);
            assertNoLockFailures();
        }
    }

    @Test
    @DisplayName("답이 권한 행을 잠근 동안 다른 폰에서 승인해도 둘 다 202이고 한 번씩만 등록됨")
    void answerAgainstApproval() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            resetData();
            propose(TASK, PLAN);
            insertCardTask(ANSWERED, OTHER_DEVICE);
            Role answer = Role.pausedAfter("ANSWER", "lock");
            Role approve = Role.running("APPROVE");
            Future<Integer> answering = allow(answer, OTHER_DEVICE, ANSWERED);
            answer.awaitPaused();
            Future<Integer> approving = SiteLockProbe.submit(threads, approve,
                () -> approve(1).andReturn().getResponse().getStatus());
            monitor.awaitWait(approve, answer, "site_permissions");
            answer.release();

            assertThat(get(answering)).isEqualTo(202);
            assertThat(get(approving)).isEqualTo(202);
            assertThat(planStatuses(TASK)).containsExactly("APPROVED");
            assertThat(queued()).isEqualTo(2);
            assertNoLockFailures();
        }
    }

    // 루프의 결과를 반영하는 TaskRunService와 같은 READ_COMMITTED
    private Future<Outcome> proposeAs(Role role) {
        TransactionTemplate readCommitted = new TransactionTemplate(transaction.getTransactionManager());
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return SiteLockProbe.submit(threads, role, () -> readCommitted.execute(
            status -> proposals.propose(TASK, version(TASK), PLAN).outcome()));
    }

    private Future<Integer> allow(Role role, long device, long taskId) {
        long card = number("SELECT pending_message_id FROM tasks WHERE id = ?", taskId);
        return SiteLockProbe.submit(threads, role, () -> mockMvc.perform(post("/api/tasks/{id}/messages", taskId)
            .with(authentication(UsernamePasswordAuthenticationToken.authenticated(USER, null, List.of())))
            .header("Device-Id", device).header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"messageId\":%d,\"optionId\":\"ALLOW\",\"text\":null}".formatted(card)))
            .andReturn().getResponse().getStatus());
    }

    // 사이트 허용 카드에 답하기를 기다리는 작업
    private void insertCardTask(long taskId, long device) {
        insertTask(taskId);
        jdbc.update("""
            INSERT INTO task_messages (user_id, task_id, role, type, content, payload, created_at)
            VALUES (1, ?, 'AGENT', 'SITE_PERMISSION', '카드', ?, NOW(6))
            """, taskId, FIXTURES.at("/cards/SITE_PERMISSION").toString());
        jdbc.update("""
            UPDATE tasks SET device_id = ?, status = 'AWAITING_INPUT', expires_at = NOW(6) + INTERVAL 24 HOUR,
                   pending_message_id = (SELECT MAX(id) FROM task_messages WHERE task_id = ?) WHERE id = ?
            """, device, taskId, taskId);
    }

    private static <T> T get(Future<T> future) throws Exception {
        return future.get(20, TimeUnit.SECONDS);
    }

    private void assertNoLockFailures() {
        assertThat(monitor.failures()).as("InnoDB의 교착과 잠금 시간 초과").isEqualTo(before);
    }
}
