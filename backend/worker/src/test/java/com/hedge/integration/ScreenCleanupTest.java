package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.LoopResult.Answered;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.LoopResult.Stopped;
import com.hedge.agent.tool.AskCall;
import com.hedge.browser.command.BrowserCommandErrorCode;
import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.command.ResultErrorCode;
import com.hedge.browser.permission.SitePermissionErrorCode;
import com.hedge.common.error.BusinessException;
import com.hedge.task.EventOutcome;
import com.hedge.task.TaskStatus;
import com.hedge.task.approval.ApprovalBrowser;
import com.hedge.task.queue.TaskRun;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.RepetitionInfo;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;

// 작업이 끝나면 저장한 화면을 지우고, 재전송과 반영 여부를 판단할 정보는 남기는지
class ScreenCleanupTest extends IntegrationTestSupport {

    private static final int ROUNDS = 20;

    @Autowired
    ApprovalBrowser approvalBrowser;

    PracticePhone phone;

    @BeforeEach
    void createPhone() {
        phone = newPhone();
        allowSite(phone.userId);
    }

    // 작업을 끝내는 경로. 사용자의 거절(REJECTED)은 HEDGEV2-20에서 확인
    enum End { ANSWERED, STOPPED, GAVE_UP, REPORTED_FAILURE, CANCELED, FAILED, EXPIRED, REVOKED }

    @ParameterizedTest
    @EnumSource
    @DisplayName("제출하기 전에 끝난 작업은 읽은 화면을 지우고, 같은 결과는 받아들이고 다른 결과는 거절함")
    void clearsScreensWhenEnded(End end) {
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        phone.step();
        assertThat(screens(taskId)).isEqualTo(1);
        List<String> before = evidence(taskId);

        switch (end) {
            case ANSWERED -> apply(taskId, new Answered("알려 드릴게요."));
            case STOPPED -> apply(taskId, new Stopped(Stopped.Reason.MODEL_CALL_LIMIT));
            case GAVE_UP -> taskRunService.giveUp(takeQueued(taskId));
            case REPORTED_FAILURE -> apply(taskId, new AskUser(AskCall.result("못 했어요.", "실패", AskCall.Status.FAILED)));
            case CANCELED, FAILED, EXPIRED -> {
                if (end == End.EXPIRED) { // 만료는 답을 기다리는 작업에서만 가능
                    apply(taskId, new AskUser(AskCall.question("언제로 할까요?", List.of())));
                }
                finish(taskId, TaskStatus.valueOf(end.name()), false);
            }
            case REVOKED -> {
                agentRunner.run(takeQueued(taskId)); // 승인 카드까지 보낸 작업이라야 해제할 때 끝남
                revocationService.revoke(phone.userId, siteId(phone.userId));
            }
        }

        assertThat(status(taskId)).isIn("COMPLETED", "FAILED", "CANCELED", "EXPIRED");
        assertCleared(taskId, before);
    }

    @Test
    @DisplayName("승인한 내용을 제출하고 완료하면 읽기, 입력, 제출, 다시 읽기의 화면을 모두 지움")
    void clearsScreensWhenCompleted() {
        long taskId = readyToReport();
        assertThat(screens(taskId)).isEqualTo(4);
        List<String> before = evidence(taskId);

        agentRunner.run(takeQueued(taskId));

        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertCleared(taskId, before);
        assertThat(approvalBrowser.mayHaveSubmitted(taskId)).isTrue();
    }

    @Test
    @DisplayName("승인받고 제출하지 못한 채 실패로 끝나도 화면을 지움")
    void clearsScreensWhenResultFailed() {
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        List<String> before = evidence(taskId);

        apply(taskId, new AskUser(AskCall.result("못 했어요.", "실패", AskCall.Status.FAILED)));

        assertThat(status(taskId)).isEqualTo("FAILED");
        assertThat(plans(taskId)).containsExactly("FAILED");
        assertCleared(taskId, before);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    @DisplayName("반영됐는지 모르는 채 끝난 작업도 화면을 지우고, 결과 불명의 근거와 해제 보류는 그대로 남음")
    void keepsUnknownOutcomeAfterClearing(boolean unknownError) {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        CommandResult result = phone.execute(click);
        phone.send(click, unknownError ? PracticePhone.failed(ResultErrorCode.RESULT_UNKNOWN) : result);
        List<String> before = evidence(taskId);
        int submitted = phone.submitted.size();

        finish(taskId, TaskStatus.CANCELED, true);

        assertCleared(taskId, before);
        assertThat(needsReconciliation(taskId)).isTrue();
        assertThat(plans(taskId)).containsExactly("APPROVED");
        assertThat(approvalBrowser.mayHaveSubmitted(taskId)).isTrue();
        assertThat(revoke()).isEqualTo(SitePermissionErrorCode.EXECUTION_IN_PROGRESS.name());
        assertThat(phone.claim()).isEmpty();
        assertThat(phone.submitted).hasSize(submitted);
    }

    // 결과 확인이 필요한 작업이라도 끝났으면 화면을 저장하지 않음
    @ParameterizedTest
    @CsvSource({"CANCELED,true", "CANCELED,false", "FAILED,true", "FAILED,false"})
    @DisplayName("끝난 뒤 도착한 제출 결과는 화면 없이 저장하고, 재전송을 처음 받은 내용으로 구분함")
    void dropsScreenArrivingAfterEnd(TaskStatus end, boolean outcomeUnknown) {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        CommandResult result = phone.execute(click);
        finish(taskId, end, outcomeUnknown);
        String task = taskRow(taskId);

        phone.send(click, result);

        assertThat(commands(taskId).getLast()).isEqualTo("CLICK DONE -");
        assertThat(taskRow(taskId)).isEqualTo(task);
        assertThat(approvalBrowser.mayHaveSubmitted(taskId)).isTrue();
        assertCleared(taskId, evidence(taskId));
    }

    @Test
    @DisplayName("만료된 뒤 온 결과의 화면도 작업이 끝나면 지우고, 늦게 온 결과라는 표시는 남김")
    void clearsLateScreen() {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        jdbcClient.sql("""
            UPDATE browser_commands SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE WHERE id = ?
            """).param(click.commandId()).update();
        phone.send(click, phone.execute(click));
        List<String> before = evidence(taskId);
        assertThat(before.getLast()).startsWith("CLICK SENT").contains("late=true");

        finish(taskId, TaskStatus.CANCELED, true);

        assertCleared(taskId, before);
        assertThat(approvalBrowser.mayHaveSubmitted(taskId)).isTrue();
    }

    @Test
    @DisplayName("끝내는 트랜잭션이 취소되면 작업, 제안, 화면이 모두 그대로 남음")
    void rollsBackWithTask() {
        long taskId = readyToReport();
        String task = taskRow(taskId);
        List<String> before = evidence(taskId);

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(status -> {
            assertThat(taskStateService.finish(taskId, TaskStatus.CANCELED, null, "취소했어요.", true))
                .isEqualTo(EventOutcome.ACCEPTED);
            throw new IllegalStateException("rolled back");
        })).hasMessage("rolled back");

        assertThat(taskRow(taskId)).isEqualTo(task);
        assertThat(plans(taskId)).containsExactly("APPROVED");
        assertThat(evidence(taskId)).isEqualTo(before);
        assertThat(screens(taskId)).isEqualTo(4);
        agentRunner.run(takeQueued(taskId)); // 남은 화면으로 이어서 끝낼 수 있음
        assertThat(status(taskId)).isEqualTo("COMPLETED");
    }

    // ───── 동시에 처리 ─────

    @Test
    @DisplayName("결과를 저장하는 동안 취소하면 저장이 끝나기를 기다렸다가 방금 저장한 화면까지 지움")
    void clearsScreenSavedJustBeforeEnd() throws Exception {
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand open = phone.claim().orElseThrow();
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> ending = transactionTemplate.execute(status -> {
                phone.send(open, phone.execute(open));
                assertThat(screens(taskId)).isEqualTo(1);
                Future<?> started = executor.submit(() -> finish(taskId, TaskStatus.CANCELED, false));
                assertBlocked(started);
                return started;
            });
            ending.get(20, TimeUnit.SECONDS);
        }

        assertThat(status(taskId)).isEqualTo("CANCELED");
        assertCleared(taskId, evidence(taskId));
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("결과 저장, 취소, 해제가 겹쳐도 교착이 없고 끝난 작업에 화면이 남지 않음")
    void endsAgainstResultAndRevocation(RepetitionInfo round) throws Exception {
        long headStart = round.getCurrentRepetition() % 4 * 10L; // 저장이 먼저 끝나는 경우도 나오게 함
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand open = phone.claim().orElseThrow();
        CommandResult result = phone.execute(open);

        List<String> results = together(List.of(
            () -> {
                phone.send(open, result);
                return "OK";
            },
            () -> {
                Thread.sleep(headStart);
                finish(taskId, TaskStatus.CANCELED, false);
                return "OK";
            },
            this::revoke));

        assertThat(results).containsOnly("OK");
        assertThat(status(taskId)).isEqualTo("CANCELED");
        assertThat(commands(taskId)).containsExactly("OPEN DONE -");
        assertCleared(taskId, evidence(taskId));
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("완료, 같은 결과의 재전송, 해제가 겹쳐도 교착이 없고 한 번만 완료함")
    void completesAgainstResendAndRevocation() throws Exception {
        long taskId = readyToReport();
        List<String> before = evidence(taskId);
        TaskRun run = takeQueued(taskId);
        ClaimedCommand read = phone.sent.keySet().stream().reduce((first, last) -> last).orElseThrow();
        CommandResult result = phone.sent.get(read);

        List<String> results = together(List.of(
            () -> {
                agentRunner.run(run);
                return "OK";
            },
            () -> {
                commandService.saveResult(phone.userId, phone.deviceId, read.commandId(), result);
                return "OK";
            },
            this::revoke));

        assertThat(results.subList(0, 2)).containsOnly("OK");
        assertThat(results.getLast()).isIn("OK", SitePermissionErrorCode.EXECUTION_IN_PROGRESS.name());
        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(plans(taskId)).containsExactly("DONE");
        assertThat(phone.submitted).hasSize(1);
        assertCleared(taskId, before);
    }

    /**
     * 해제가 작업을 잠근 뒤에 생긴 작업은 해제가 잠그지 못함. 해제가 앞 작업의 안내를 먼저 저장하면 users를 잠근 채 그 작업의
     * 제안을 기다리고, 그 작업을 끝내는 쪽은 제안을 잠근 채 users를 기다려 교착됨.
     */
    @Test
    @DisplayName("해제하는 동안 새로 생긴 작업을 다른 요청이 끝내고 있어도 교착되지 않음")
    void revokesWhileNewTaskEnds() throws Exception {
        long first = requestUntilPlan(phone);
        PracticePhone other = newPhone(phone.userId);
        CountDownLatch planLocked = new CountDownLatch(1);
        CountDownLatch writeNotice = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            record Started(Future<String> revoke, Future<?> ending, long second) {
            }
            Started started = transactionTemplate.execute(status -> {
                jdbcClient.sql("SELECT id FROM tasks WHERE id = ? FOR UPDATE").param(first).query(Long.class).single();
                Future<String> revoking = executor.submit(this::revoke);
                assertBlocked(revoking); // first를 기다림. 잠글 작업은 이미 정함
                long created = createPlanInOtherThread(other);
                Future<?> finishing = executor.submit(() -> transactionTemplate.executeWithoutResult(inner -> {
                    taskStateService.finish(created, TaskStatus.CANCELED, null, null, false);
                    planLocked.countDown();
                    await(writeNotice);
                    taskStateService.writeUserText(created, "그만할래요."); // users는 마지막에 잠금
                }));
                await(planLocked);
                return new Started(revoking, finishing, created);
            });
            assertBlocked(started.revoke()); // 새 작업의 제안을 기다림
            // 기다리는 동안 순서가 뒤인 행을 잡고 있지 않음. 잡고 있으면 바로 예외
            jdbcClient.sql("SELECT id FROM browser_commands WHERE task_id = ? FOR UPDATE NOWAIT")
                .param(first).query(Long.class).list();
            jdbcClient.sql("SELECT id FROM users WHERE id = ? FOR UPDATE NOWAIT")
                .param(phone.userId).query(Long.class).single();
            writeNotice.countDown();
            started.ending().get(20, TimeUnit.SECONDS);
            assertThat(started.revoke().get(20, TimeUnit.SECONDS)).isEqualTo("OK");
            long second = started.second();
            assertThat(status(first)).isEqualTo("CANCELED");
            assertThat(status(second)).isEqualTo("CANCELED");
            assertThat(plans(first)).containsExactly("CANCELED");
            assertThat(plans(second)).containsExactly("CANCELED");
            assertThat(conversation(phone).messages()).filteredOn(message -> message.taskId() == first)
                .last().satisfies(message -> assertThat(message.content()).startsWith("사이트 허용을 해제해서"));
        }
    }

    // 바깥 트랜잭션에 참여하지 않도록 다른 스레드에서 만듦
    private long createPlanInOtherThread(PracticePhone other) {
        try (ExecutorService executor = Executors.newSingleThreadExecutor()) {
            return executor.submit(() -> requestUntilPlan(other)).get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static void assertBlocked(Future<?> future) {
        assertThatThrownBy(() -> future.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    // ───── 확인 ─────

    // 화면은 없고 나머지는 그대로이며, 처음 받은 내용으로 재전송을 구분하는지
    private void assertCleared(long taskId, List<String> before) {
        assertThat(screens(taskId)).isZero();
        assertThat(evidence(taskId)).isEqualTo(before);
        String task = taskRow(taskId);
        List<TaskRun> queued = queued(taskId);
        phone.sent.forEach((command, result) -> {
            commandService.saveResult(phone.userId, phone.deviceId, command.commandId(), result);
            assertThatThrownBy(() -> commandService.saveResult(phone.userId, phone.deviceId, command.commandId(),
                PracticePhone.failed(ResultErrorCode.PAGE_LOAD_FAILED)))
                .isInstanceOfSatisfying(BusinessException.class,
                    e -> assertThat(e.getErrorCode()).isEqualTo(BrowserCommandErrorCode.BROWSER_RESULT_CONFLICT));
        });
        assertThat(screens(taskId)).isZero();
        assertThat(evidence(taskId)).isEqualTo(before);
        assertThat(taskRow(taskId)).isEqualTo(task);
        assertThat(queued(taskId)).isEqualTo(queued);
    }

    private long screens(long taskId) {
        return number("SELECT COUNT(*) FROM browser_commands c WHERE c.task_id = ? AND " + HAS_SCREEN, taskId);
    }

    // 화면을 지워도 남아야 하는 것. 사이트는 주소에서 경로를 뺀 값
    private List<String> evidence(long taskId) {
        return jdbcClient.sql("""
            SELECT CONCAT_WS(' ', c.type, c.status, c.error_code, c.sent_at, c.completed_at, c.planned_action_id,
                   c.result ->> '$.digest', CONCAT('late=', c.result ->> '$.late'), c.result ->> '$.result.status',
                   c.result ->> '$.result.errorCode', REGEXP_SUBSTR(c.result ->> '$.result.screen.url', '^https?://[^/]+'))
            FROM browser_commands c WHERE c.task_id = ? AND c.result IS NOT NULL ORDER BY c.command_no
            """).param(taskId).query(String.class).list();
    }

    private String taskRow(long taskId) {
        return text("SELECT CONCAT_WS(' ', status, version, reconciliation_required, fail_reason) FROM tasks WHERE id = ?",
            taskId);
    }

    // ───── 준비 ─────

    private void apply(long taskId, LoopResult result) {
        TaskRun run = takeQueued(taskId);
        assertThat(taskRunService.start(run)).isPresent();
        assertThat(taskRunService.apply(run, result)).isTrue();
    }

    private void finish(long taskId, TaskStatus end, boolean outcomeUnknown) {
        transactionTemplate.executeWithoutResult(status ->
            taskStateService.finish(taskId, end, null, "끝냈어요.", outcomeUnknown));
    }

    private String revoke() {
        Callable<String> revoke = () -> {
            revocationService.revoke(phone.userId, siteId(phone.userId));
            return "OK";
        };
        try {
            return revoke.call();
        } catch (BusinessException e) {
            return ((Enum<?>) e.getErrorCode()).name();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private long submitting() {
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        agentRunner.run(takeQueued(taskId));
        assertThat(phone.step()).isTrue();
        agentRunner.run(takeQueued(taskId));
        assertThat(commands(taskId).getLast()).isEqualTo("CLICK PENDING -");
        return taskId;
    }

    // 제출하고 다시 읽기까지 마쳐 다음 실행이 결과 보고인 작업
    private long readyToReport() {
        long taskId = submitting();
        assertThat(phone.step()).isTrue();
        agentRunner.run(takeQueued(taskId));
        assertThat(phone.step()).isTrue();
        return taskId;
    }
}
