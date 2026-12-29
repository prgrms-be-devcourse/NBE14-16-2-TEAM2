package com.hedge.api.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.tool.ActCall;
import com.hedge.browser.permission.SiteLockProbe;
import com.hedge.browser.permission.SiteLockProbe.LockFailures;
import com.hedge.browser.permission.SiteLockProbe.Monitor;
import com.hedge.browser.permission.SiteLockProbe.Role;
import com.hedge.task.TaskRunService;
import com.hedge.task.queue.TaskRun;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

/**
 * 사이트 허용 카드의 답과 워커, 명령 전달, 결과 저장, 허용 해제를 실제 API와 서비스로 겹침(HEDGEV2-66).
 * 다른 연결이 정한 행을 실제로 기다리는 것을 확인한 뒤에만 다음 단계로 넘김.
 */
@Import(SiteLockProbe.class)
class SiteAllowRaceApiTest extends TaskResponseTestSupport {

    private static final String SITE = "https://example.com";
    private static final int ROUNDS = 10;

    @Autowired
    TaskRunService taskRunService;

    private final ExecutorService threads = Executors.newFixedThreadPool(4);

    Monitor monitor;
    LockFailures before;

    @BeforeEach
    void countFailures() {
        monitor = new Monitor(MYSQL);
        before = monitor.failures();
    }

    @AfterEach
    void stopThreads() {
        threads.shutdownNow();
    }

    @Test
    @DisplayName("두 폰에서 같은 사이트를 처음 허용하는 답 세 개가 엇갈려도 모두 202이고 한 번씩만 반영됨")
    void firstAllowFromTwoDevices() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            createOwner();
            long otherDevice = newDevice(userId);
            long first = cardTask(deviceId);
            long stale = cardTask(otherDevice);
            long next = cardTask(deviceId);
            Role staleRole = Role.pausedAfter("STALE", "lockUser");
            Future<Integer> staleAnswer = answerAfterFirstAllow(first, staleRole, otherDevice, stale);
            Role nextRole = Role.running("NEXT");
            Future<Integer> nextAnswer = allow(nextRole, deviceId, next);
            monitor.awaitWait(nextRole, staleRole, "users");
            staleRole.release();

            assertThat(get(staleAnswer)).isEqualTo(202);
            assertThat(get(nextAnswer)).isEqualTo(202);
            assertThat(sites()).containsExactly("ALLOWED");
            for (long task : new long[] {first, stale, next}) {
                assertAnsweredOnce(task);
            }
            assertNoLockFailures();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"ALLOWED", "REVOKED"})
    @DisplayName("답을 저장하는 동안 워커가 같은 사이트를 열어도 답은 202이고 명령도 저장됨. 폰 하나로 생기는 순서")
    void answerAgainstWorker(String status) throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            createOwner();
            insertSite(status);
            long answered = cardTask(deviceId);
            long running = newTask("PLANNING");
            Role answer = Role.pausedAfter("ANSWER", "lock");
            Role worker = Role.running("WORKER");
            Future<Integer> answering = allow(answer, deviceId, answered);
            answer.awaitPaused();
            Future<Boolean> opening = SiteLockProbe.submit(threads, worker, () -> openByWorker(running));
            monitor.awaitWait(worker, answer, "site_permissions");
            answer.release();

            assertThat(get(answering)).isEqualTo(202);
            assertThat(get(opening)).isTrue();
            assertAnsweredOnce(answered);
            assertThat(commandStatuses(running)).containsExactly("PENDING");
            assertNoLockFailures();
        }
    }

    @Test
    @DisplayName("답을 저장하는 동안 다른 폰이 같은 사이트의 명령을 가져가도 둘 다 성공함")
    void answerAgainstClaim() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            createOwner();
            insertSite("ALLOWED");
            long otherDevice = newDevice(userId);
            long answered = cardTask(deviceId);
            long delivering = taskOn(otherDevice);
            openByWorker(delivering);
            Role answer = Role.pausedAfter("ANSWER", "lock");
            Role claim = Role.running("CLAIM");
            Future<Integer> answering = allow(answer, deviceId, answered);
            answer.awaitPaused();
            Future<Integer> claiming = SiteLockProbe.submit(threads, claim, () -> claim(otherDevice).getStatus());
            monitor.awaitWait(claim, answer, "site_permissions");
            answer.release();

            assertThat(get(answering)).isEqualTo(202);
            assertThat(get(claiming)).isEqualTo(200);
            assertThat(commandStatuses(delivering)).containsExactly("SENT");
            assertNoLockFailures();
        }
    }

    // 결과 저장은 폰을 잠그지 않아 폰 하나로도 겹침
    @Test
    @DisplayName("답을 저장하는 동안 같은 폰이 다른 명령의 결과를 보내도 둘 다 성공하고 화면이 남음")
    void answerAgainstResult() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            createOwner();
            insertSite("ALLOWED");
            long answered = cardTask(deviceId);
            long delivering = taskOn(deviceId);
            openByWorker(delivering);
            assertThat(claim(deviceId).getStatus()).isEqualTo(200);
            jdbcClient.sql("DELETE FROM scheduled_tasks").update();
            Role answer = Role.pausedAfter("ANSWER", "lock");
            Role result = Role.running("RESULT");
            Future<Integer> answering = allow(answer, deviceId, answered);
            answer.awaitPaused();
            Future<Integer> saving = SiteLockProbe.submit(threads, result, () -> sendResult(delivering));
            monitor.awaitWait(result, answer, "site_permissions");
            answer.release();

            assertThat(get(answering)).isEqualTo(202);
            assertThat(get(saving)).isEqualTo(204);
            assertAnsweredOnce(answered);
            assertThat(number("""
                SELECT COUNT(*) FROM browser_commands WHERE task_id = ? AND status = 'DONE' AND result LIKE '%신청하기%'
                """, delivering)).isEqualTo(1);
            assertThat(queued(delivering)).isEqualTo(1);
            assertNoLockFailures();
        }
    }

    @Test
    @DisplayName("처음 허용하는 답이 진행 중이면 해제는 그 작업을 기다렸다가 해제함. 늦은 답이 해제를 되돌리지 않음")
    void revokeWaitsForStaleAnswer() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            createOwner();
            long otherDevice = newDevice(userId);
            long first = cardTask(deviceId);
            long stale = cardTask(otherDevice);
            Role staleRole = Role.pausedAfter("STALE", "lockUser");
            Future<Integer> staleAnswer = answerAfterFirstAllow(first, staleRole, otherDevice, stale);
            Role revoke = Role.running("REVOKE");
            Future<Integer> revoking = revoke(revoke);
            monitor.awaitWait(revoke, staleRole, "tasks");
            staleRole.release();

            assertThat(get(staleAnswer)).isEqualTo(202);
            assertThat(get(revoking)).isEqualTo(204);
            assertThat(sites()).containsExactly("REVOKED");
            assertAnsweredOnce(stale);
            assertThat(openByWorker(stale)).isTrue(); // 이어서 실행해도 명령 대신 다시 물음
            assertThat(commandStatuses(stale)).isEmpty();
            assertThat(taskStatus(stale)).isEqualTo("AWAITING_INPUT");
            assertNoLockFailures();
        }
    }

    @Test
    @DisplayName("해제가 작업을 모두 잠근 뒤에 생긴 카드에 답하면 해제가 끝난 뒤 다시 허용되고, 취소된 제안과 명령은 되살아나지 않음")
    void answerOnTaskCreatedDuringRevoke() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            createOwner();
            insertSite("ALLOWED");
            long waiting = newTask("AWAITING_APPROVAL");
            insertPlan(waiting);
            long delivering = taskOn(deviceId);
            openByWorker(delivering);
            Role revoke = Role.pausedAfter("REVOKE", "revoke");
            Future<Integer> revoking = revoke(revoke);
            revoke.awaitPaused();
            long late = cardTask(deviceId);
            Role answer = Role.running("ANSWER");
            Future<Integer> answering = allow(answer, deviceId, late);
            monitor.awaitWait(answer, revoke, "site_permissions");
            revoke.release();

            assertThat(get(revoking)).isEqualTo(204);
            assertThat(get(answering)).isEqualTo(202);
            assertAnsweredOnce(late);
            assertThat(sites()).containsExactly("ALLOWED"); // 해제한 뒤에 처리된 명시적인 허용
            assertThat(taskStatus(waiting)).isEqualTo("CANCELED");
            assertThat(number("SELECT COUNT(*) FROM planned_actions WHERE task_id = ? AND status = 'CANCELED'", waiting))
                .isEqualTo(1);
            assertThat(commandStatuses(delivering)).containsExactly("CANCELED");
            assertThat(claim(deviceId).getStatus()).isEqualTo(204); // 보낼 명령이 없음
            assertNoLockFailures();
        }
    }

    @Test
    @DisplayName("보낸 쓰기의 결과를 기다리는 동안 답과 해제가 겹치면 답은 202, 해제는 409이고 허용한 시각이 그대로임")
    void revokeStaysRejectedWhileExecuting() throws Exception {
        for (int round = 0; round < ROUNDS; round++) {
            createOwner();
            insertSite("ALLOWED");
            long executing = newTask("EXECUTING");
            insertPlan(executing);
            jdbcClient.sql("UPDATE planned_actions SET status = 'APPROVED' WHERE task_id = ?").param(executing).update();
            Map<String, Object> site = site();
            long answered = cardTask(deviceId);
            Role answer = Role.pausedAfter("ANSWER", "lock");
            Role revoke = Role.running("REVOKE");
            Future<Integer> answering = allow(answer, deviceId, answered);
            answer.awaitPaused();
            Future<Integer> revoking = revoke(revoke);
            monitor.awaitWait(revoke, answer, "tasks");
            answer.release();

            assertThat(get(answering)).isEqualTo(202);
            assertThat(get(revoking)).isEqualTo(409);
            assertThat(site()).isEqualTo(site);
            assertThat(taskStatus(executing)).isEqualTo("EXECUTING");
            assertNoLockFailures();
        }
    }

    // 첫 답이 권한 행을 만들고 커밋하기 전에 행이 없다고 읽은 답을, users를 얻은 직후에 멈춰 둠
    private Future<Integer> answerAfterFirstAllow(long first, Role staleRole, long staleDevice, long stale)
        throws Exception {
        Role firstRole = Role.pausedAfter("FIRST", "lockUser");
        Future<Integer> firstAnswer = allow(firstRole, deviceId, first);
        firstRole.awaitPaused();
        Future<Integer> staleAnswer = allow(staleRole, staleDevice, stale);
        monitor.awaitWait(staleRole, firstRole, "users");
        firstRole.release();
        assertThat(get(firstAnswer)).isEqualTo(202);
        staleRole.awaitPaused();
        assertThat(staleRole.firstResult("findId")).isEqualTo("Optional.empty");
        return staleAnswer;
    }

    private Future<Integer> allow(Role role, long device, long taskId) {
        long card = number("SELECT pending_message_id FROM tasks WHERE id = ?", taskId);
        long owner = userId;
        return SiteLockProbe.submit(threads, role,
            () -> answer(owner, device, taskId, option(card, "ALLOW")).andReturn().getResponse().getStatus());
    }

    private Future<Integer> revoke(Role role) {
        long siteId = number("SELECT id FROM site_permissions WHERE user_id = ?", userId);
        return SiteLockProbe.submit(threads, role, () -> mockMvc.perform(
            delete("/api/sites/{siteId}", siteId).with(login(userId))).andReturn().getResponse().getStatus());
    }

    private boolean openByWorker(long taskId) {
        long version = number("SELECT version FROM tasks WHERE id = ?", taskId);
        return taskRunService.apply(
            new TaskRun(taskId, version), new LoopResult.RunOnPhone(ActCall.open(SITE + "/meetup/apply")));
    }

    private MockHttpServletResponse claim(long device) throws Exception {
        return mockMvc.perform(post("/api/browser-commands/claim").with(login(userId)).header("Device-Id", device))
            .andReturn().getResponse();
    }

    private int sendResult(long taskId) throws Exception {
        String result = JsonMapper.builder().build().readTree(Files.readString(Path.of("../../docs/contracts/fixtures.json")))
            .at("/commandResults/501").toString();
        long command = number("SELECT MAX(id) FROM browser_commands WHERE task_id = ?", taskId);
        return mockMvc.perform(post("/api/browser-commands/{id}/result", command).with(login(userId))
            .header("Device-Id", deviceId).contentType(MediaType.APPLICATION_JSON).content(result))
            .andReturn().getResponse().getStatus();
    }

    private static <T> T get(Future<T> future) throws Exception {
        return future.get(20, TimeUnit.SECONDS);
    }

    private long taskOn(long device) {
        long taskId = newTask("PLANNING");
        jdbcClient.sql("UPDATE tasks SET device_id = ? WHERE id = ?").params(device, taskId).update();
        return taskId;
    }

    private long cardTask(long device) {
        long taskId = taskOn(device);
        ask(taskId, "SITE_PERMISSION", SITE_PERMISSION);
        return taskId;
    }

    private void insertSite(String status) {
        jdbcClient.sql("""
            INSERT INTO site_permissions (user_id, site_origin, status, allowed_at, created_at, updated_at)
            VALUES (?, ?, ?, '2026-01-01', '2026-01-01', '2026-01-01')
            """).params(userId, SITE, status).update();
    }

    private void insertPlan(long taskId) {
        jdbcClient.sql("""
            INSERT INTO planned_actions
                (task_id, site_permission_id, plan_version, target_url, title, input_values, status, created_at)
            VALUES (?, ?, 1, 'https://example.com/apply', '신청', '[]', 'PENDING', UTC_TIMESTAMP(6))
            """).params(taskId, site().get("id")).update();
    }

    // 답은 한 번만 저장되고 다음 실행도 한 번만 등록됨
    private void assertAnsweredOnce(long taskId) {
        assertThat(taskStatus(taskId)).isEqualTo("PLANNING");
        assertThat(userTexts(taskId)).containsExactly("허용");
        assertThat(queued(taskId)).isEqualTo(1);
    }

    private void assertNoLockFailures() {
        assertThat(monitor.failures()).as("InnoDB의 교착과 잠금 시간 초과").isEqualTo(before);
    }

    private Map<String, Object> site() {
        return jdbcClient.sql("SELECT * FROM site_permissions WHERE user_id = ?").param(userId).query().singleRow();
    }

    private List<String> sites() {
        return jdbcClient.sql("SELECT status FROM site_permissions WHERE user_id = ?")
            .param(userId).query(String.class).list();
    }

    private List<String> commandStatuses(long taskId) {
        return jdbcClient.sql("SELECT status FROM browser_commands WHERE task_id = ? ORDER BY command_no")
            .param(taskId).query(String.class).list();
    }
}
