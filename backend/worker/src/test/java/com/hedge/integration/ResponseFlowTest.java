package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.UserReply;
import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.command.ResultErrorCode;
import com.hedge.browser.permission.SitePermissionErrorCode;
import com.hedge.common.error.BusinessException;
import com.hedge.task.CardAnswerService;
import com.hedge.task.Conversation.Message;
import com.hedge.task.MessageType;
import com.hedge.task.TaskDetail;
import com.hedge.task.TaskExpiryService;
import com.hedge.task.TaskStatus;
import com.hedge.task.queue.TaskRun;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// 카드의 답, 거절, 만료가 실제 명령, 사이트 허용, 승인과 이어지는지 확인. 대신하는 것은 폰뿐임
class ResponseFlowTest extends IntegrationTestSupport {

    private static final ActCall INPUT = ActCall.input(List.of(new ActCall.Input(1, "이름")));
    private static final ActCall SUBMIT = ActCall.click(2);

    @Autowired
    CardAnswerService cardAnswerService;
    @Autowired
    TaskExpiryService expiryService;

    PracticePhone phone;

    @BeforeEach
    void createPhone() {
        phone = newPhone();
    }

    @Test
    @DisplayName("주소 질문 → 답 → 사이트 허용 → 읽기 → 제안 → 승인 → 제출 → 결과까지 카드의 답으로만 이어짐")
    void completesByAnswers() {
        long taskId = taskService.create(phone.userId, phone.deviceId, "모임 신청해 줘. 이름: 김민수").taskId();
        drive(phone, taskId);
        assertThat(lastMessage(taskId).type()).isEqualTo(MessageType.QUESTION);
        reply(taskId, null, PracticePhone.FORM + " 에서 해 줘");
        drive(phone, taskId);
        assertThat(lastMessage(taskId).type()).isEqualTo(MessageType.SITE_PERMISSION);
        assertThat(lastMessage(taskId).payload()).containsOnlyKeys("siteOrigin", "options");
        assertThat(commands(taskId)).isEmpty();

        reply(taskId, "ALLOW", null);
        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("AWAITING_APPROVAL");
        assertThat(detail(taskId).planVersion()).isEqualTo(1);
        assertThat(phone.submitted).isEmpty();
        approve(phone, taskId, 1);
        drive(phone, taskId);

        assertThat(phone.submitted).containsExactly(Map.of("이름", "김민수"));
        assertThat(commands(taskId)).containsExactly("OPEN DONE -", "INPUT DONE -", "CLICK DONE -", "READ DONE -");
        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(detail(taskId).messages()).extracting(Message::type).containsExactly(
            MessageType.TEXT, MessageType.QUESTION, MessageType.TEXT, MessageType.SITE_PERMISSION, MessageType.TEXT,
            MessageType.PLAN, MessageType.RESULT);
    }

    @Test
    @DisplayName("DENY로 답하면 허용을 저장하지 않고 명령 없이 끝남")
    void stopsByDenial() {
        long taskId = request(phone);
        drive(phone, taskId);
        reply(taskId, "DENY", null);
        drive(phone, taskId);

        assertThat(commands(taskId)).containsExactly("OPEN FAILED SITE_NOT_ALLOWED");
        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(number("SELECT COUNT(*) FROM site_permissions WHERE user_id = ?", phone.userId)).isZero();
        assertThat(phone.url).isNull();
    }

    @Test
    @DisplayName("글이 똑같은 질문 두 개의 답을 카드마다 정확히 되살리고, 지난 카드에는 답할 수 없음")
    void restoresAnswersOfSameQuestions() {
        long taskId = request(phone);
        AskCall question = AskCall.question("언제로 할까요?", List.of("1월 10일", "1월 11일"));
        applies(taskId, new AskUser(question));
        long first = pendingMessageId(taskId);
        reply(taskId, "2", null);
        applies(taskId, new AskUser(question));
        assertThatThrownBy(() -> cardAnswerService.answer(phone.userId, phone.deviceId, taskId, first, "1", null))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode().getCode()).isEqualTo("QUESTION_OUTDATED"));
        reply(taskId, null, "둘 다 안 돼");

        assertThat(taskRunService.start(queued(taskId).getFirst()).orElseThrow().history())
            .extracting(step -> ((UserReply) step.result().data()).content()).containsExactly("1월 11일", "둘 다 안 돼");
    }

    @Test
    @DisplayName("실행하다 질문에 답해도 이전 승인으로는 입력하거나 제출하지 못하고, 새로 승인받아야 함")
    void neverReusesApprovalAfterAnswer() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        applies(taskId, new AskUser(AskCall.question("계속할까요?", List.of("네"))));
        reply(taskId, "1", null);

        for (ActCall write : List.of(INPUT, SUBMIT)) {
            applies(taskId, new RunOnPhone(write));
            assertThat(commands(taskId).getLast()).isEqualTo(write.type() + " FAILED " + ToolErrorCode.NOT_APPROVED);
        }

        assertThat(writes(taskId)).isZero();
        assertThat(phone.submitted).isEmpty();
    }

    @Test
    @DisplayName("모델이 선택지에 적은 주소는 골라도 사용자가 적은 주소가 아니고, 직접 적은 주소만 엶")
    void separatesOptionFromUserText() {
        allowSite(phone.userId);
        long taskId = request(phone);
        String url = PracticePhone.FORM + "?name=other";
        AskCall question = AskCall.question("어디로 할까요?", List.of(url));
        applies(taskId, new AskUser(question));
        reply(taskId, "1", null);
        applies(taskId, new RunOnPhone(ActCall.open(url)));
        assertThat(commands(taskId)).containsExactly("OPEN FAILED NOT_APPROVED");

        applies(taskId, new AskUser(question));
        reply(taskId, null, url);
        applies(taskId, new RunOnPhone(ActCall.open(url)));
        assertThat(commands(taskId).getLast()).isEqualTo("OPEN PENDING -");
    }

    @Test
    @DisplayName("칸을 채운 뒤 화면이 바뀌어 다시 받은 제안을 거절하면 200이고, 제출 없이 끝난 채로 남음")
    void rejectsAfterPartialInput() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        TaskRun approved = queued(taskId).getFirst();
        agentRunner.run(takeQueued(taskId));
        assertThat(phone.step()).isTrue(); // 칸만 채움
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand click = phone.claim().orElseThrow();
        CommandResult changed = PracticePhone.failed(ResultErrorCode.SCREEN_CHANGED);
        phone.send(click, changed);
        drive(phone, taskId);
        assertThat(plans(taskId)).containsExactly("SUPERSEDED", "PENDING");

        approvalService.reject(phone.userId, phone.deviceId, taskId, 2, null);
        List<String> commands = commands(taskId);
        long version = number("SELECT version FROM tasks WHERE id = ?", taskId);

        // 끝난 뒤 같은 결과가 다시 오고, 지난 큐 작업이 다시 실행되고, 폰이 명령을 물어봐도 그대로
        phone.send(click, changed);
        agentRunner.run(approved);
        agentRunner.run(new TaskRun(taskId, version));
        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("REJECTED");
        assertThat(number("SELECT version FROM tasks WHERE id = ?", taskId)).isEqualTo(version);
        assertThat(plans(taskId)).containsExactly("SUPERSEDED", "CANCELED");
        assertThat(commands(taskId)).isEqualTo(commands);
        assertThat(queued(taskId)).isEmpty();
        assertThat(phone.submitted).isEmpty();
    }

    @Test
    @DisplayName("결과를 모르는 제출 뒤의 질문은 답해도 다시 제출하지 않고, 확인이 필요한 상태가 유지됨")
    void neverResubmitsAfterAnswer() {
        long taskId = submittedWithUnknownResult();
        reply(taskId, null, "모르겠어");
        drive(phone, taskId);

        assertThat(phone.submitted).hasSize(1);
        assertThat(writes(taskId)).isEqualTo(2); // 입력과 제출 한 번씩
        assertThat(needsReconciliation(taskId)).isTrue();
        assertThat(status(taskId)).isNotIn("COMPLETED", "FAILED");
    }

    @Test
    @DisplayName("결과를 모르는 제출 뒤에 만료되면 반영 여부를 단정하지 않고, 늦은 결과와 다시 온 결과로도 되살아나지 않음")
    void expiresWithUnknownResult() {
        long taskId = submittedWithUnknownResult();
        long clickId = number("SELECT id FROM browser_commands WHERE task_id = ? AND type = 'CLICK'", taskId);

        assertThat(expiryService.expire(taskId, Instant.now().plus(Duration.ofHours(25)))).isTrue();
        commandService.saveResult(
            phone.userId, phone.deviceId, clickId, PracticePhone.failed(ResultErrorCode.RESULT_UNKNOWN));
        drive(phone, taskId);

        TaskDetail expired = detail(taskId);
        assertThat(expired.status()).isEqualTo(TaskStatus.EXPIRED);
        assertThat(expired.reconciliationRequired()).isTrue();
        assertThat(expired.messages().getLast().content()).contains("반영됐는지 확인하지 못했어요");
        assertThat(expired.messages()).extracting(Message::type).doesNotContain(MessageType.RESULT);
        assertThat(plans(taskId)).containsExactly("APPROVED");
        assertThat(phone.submitted).hasSize(1);
        assertThat(queued(taskId)).isEmpty();
    }

    // 지금의 동작을 기록한 것. 결과를 모르는 작업이 만료된 뒤의 해제는 아직 팀에서 정하지 않음 (HEDGEV2-27, 41)
    @Test
    @DisplayName("한계: 결과를 모르는 채 만료된 작업이 있으면 사이트 허용 해제가 계속 409로 보류됨")
    void blocksRevocationAfterUnknownExpiry() {
        long taskId = submittedWithUnknownResult();
        expiryService.expire(taskId, Instant.now().plus(Duration.ofHours(25)));

        assertThatThrownBy(() -> revocationService.revoke(phone.userId, siteId(phone.userId)))
            .isInstanceOfSatisfying(BusinessException.class,
                e -> assertThat(e.getErrorCode()).isEqualTo(SitePermissionErrorCode.EXECUTION_IN_PROGRESS));
    }

    // 사이트에는 제출됐지만 폰이 결과를 확인하지 못해, 루프가 사용자에게 확인을 부탁한 작업
    private long submittedWithUnknownResult() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        agentRunner.run(takeQueued(taskId));
        phone.step();
        agentRunner.run(takeQueued(taskId));
        ClaimedCommand click = phone.claim().orElseThrow();
        phone.execute(click);
        phone.send(click, PracticePhone.failed(ResultErrorCode.RESULT_UNKNOWN));
        phone.url = PracticePhone.FORM; // 다시 읽어도 신청서라 반영 여부를 알 수 없음
        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("AWAITING_INPUT");
        assertThat(needsReconciliation(taskId)).isTrue();
        return taskId;
    }

    // 루프가 이 결과를 골랐을 때
    private LoopInput applies(long taskId, LoopResult result) {
        TaskRun run = takeQueued(taskId);
        LoopInput input = taskRunService.start(run).orElseThrow();
        assertThat(taskRunService.apply(run, result)).isTrue();
        return input;
    }

    private void reply(long taskId, String optionId, String text) {
        cardAnswerService.answer(phone.userId, phone.deviceId, taskId, pendingMessageId(taskId), optionId, text);
    }

    private TaskDetail detail(long taskId) {
        return conversationService.findTask(phone.userId, taskId, null);
    }

    private Message lastMessage(long taskId) {
        return detail(taskId).messages().getLast();
    }

    private long writes(long taskId) {
        return number("SELECT COUNT(*) FROM browser_commands WHERE task_id = ? AND is_write", taskId);
    }
}
