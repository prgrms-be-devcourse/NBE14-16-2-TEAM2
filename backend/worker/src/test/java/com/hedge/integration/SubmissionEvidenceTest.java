package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.Page;
import com.hedge.agent.tool.ReadCall;
import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.command.CommandType;
import com.hedge.browser.command.ResultErrorCode;
import com.hedge.task.Conversation.Message;
import com.hedge.task.MessageType;
import com.hedge.task.queue.TaskRun;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

// 제출한 뒤의 화면을 보고 작업을 완료로 끝내는지. 모델은 항상 성공했다고 말함
class SubmissionEvidenceTest extends IntegrationTestSupport {

    PracticePhone phone;

    @BeforeEach
    void createPhone() {
        phone = newPhone();
    }

    @ParameterizedTest
    @ValueSource(strings = {"POST", "GET"})
    @DisplayName("연습용 사이트가 신청을 저장하고 보여 주는 화면이면 폼을 보내는 방식과 상관없이 완료하고, 한 번만 제출함")
    void completesOnKnownSuccessPage(String method) {
        phone.method = method;
        long taskId = submitting();

        drive(phone, taskId);

        assertThat(status(taskId)).isEqualTo("COMPLETED");
        assertThat(plans(taskId)).containsExactly("DONE");
        assertThat(needsReconciliation(taskId)).isFalse();
        assertThat(phone.submitted).containsExactly(Map.of("이름", "김민수"));
        assertThat(conversation(phone).messages().getLast().type()).isEqualTo(MessageType.RESULT);
    }

    // 모두 승인한 값이 보이고 링크만 남은 화면
    @ParameterizedTest(name = "{0}")
    @CsvSource({
        "제출하는 동안 잠긴 폼,         /meetup/apply,          백엔드 모임 신청",
        "인증번호를 기다리는 화면,      /meetup/verify,         인증번호 확인",
        "실패를 알리는 화면,            /meetup/result,         신청하지 못했습니다",
        "성공과 주소가 같은 실패 화면,  /meetup/applications/1, 신청 실패",
        "값이 우연히 같은 내 정보 화면, /me,                    내 정보",
        "신청 목록,                     /meetup/applications,   신청 내역",
        "제목만 성공과 같은 화면,       /meetup/result,         신청이 완료되었습니다",
        "값이 붙은 성공 주소,           /meetup/applications/1?preview=1, 신청이 완료되었습니다",
        "신청 번호가 없는 주소,         /meetup/applications/0, 신청이 완료되었습니다"
    })
    @DisplayName("승인한 값이 보이고 링크만 남았어도 알려진 성공 화면이 아니면 완료하지 않고, 다시 제출하지도 않음")
    void holdsOnOtherPages(String name, String path, String title) {
        long taskId = submitting();
        phone.resultPage = new Page(PracticePhone.SITE + path, title, "이름: 김민수", false, false);

        drive(phone, taskId);

        assertHeld(taskId);
    }

    @Test
    @DisplayName("성공 화면이어도 글이 잘렸으면 완료하지 않음")
    void holdsOnTruncatedPage() {
        long taskId = submitting();
        phone.resultPage = new Page(PracticePhone.RESULT, PracticePhone.RESULT_TITLE, "이름: 김민수", true, false);

        drive(phone, taskId);

        assertHeld(taskId);
    }

    @ParameterizedTest
    @ValueSource(strings = {"/meetup/applications/2", "/meetup/verify"})
    @DisplayName("제출한 뒤 다시 읽은 화면의 주소가 제출로 열린 주소와 다르면 이 제출의 결과로 보지 않음")
    void holdsWhenRereadShowsOtherPage(String path) {
        long taskId = submitting();
        phone.step();
        phone.showResult(
            new Page(PracticePhone.SITE + path, PracticePhone.RESULT_TITLE, "이름: 김민수", false, false));

        drive(phone, taskId);

        assertHeld(taskId);
    }

    @Test
    @DisplayName("제출로 열린 화면이 성공 화면이 아니면, 그 뒤 성공 화면을 읽어도 이 제출의 결과로 보지 않음")
    void holdsWhenSuccessPageOpenedLater() {
        long taskId = submitting();
        Page success = phone.resultPage;
        phone.resultPage = new Page(PracticePhone.SITE + "/meetup/verify", "인증번호 확인", null, false, false);
        phone.step();
        phone.showResult(success);

        drive(phone, taskId);

        assertHeld(taskId);
    }

    @Test
    @DisplayName("제출 결과를 모른 채 성공 화면을 읽으면 이 제출의 화면인지 알 수 없어 완료하지 않음")
    void holdsWhenOutcomeWasUnknown() {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        phone.execute(click);
        phone.send(click, PracticePhone.failed(ResultErrorCode.RESULT_UNKNOWN));

        apply(taskId, new RunOnPhone(new ReadCall(null)));
        assertThat(phone.step()).isTrue();
        apply(taskId, saysDone());

        assertHeld(taskId);
    }

    @Test
    @DisplayName("만료된 뒤 도착한 제출 결과는 성공 화면이어도 완료의 근거로 쓰지 않음")
    void holdsOnLateResult() {
        long taskId = submitting();
        ClaimedCommand click = phone.claim().orElseThrow();
        CommandResult result = phone.execute(click);
        jdbcClient.sql("""
            UPDATE browser_commands SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 MINUTE WHERE id = ?
            """).param(click.commandId()).update();
        phone.send(click, result);
        TaskRun run = new TaskRun(taskId, number("SELECT version FROM tasks WHERE id = ?", taskId));

        taskRunService.apply(run, saysDone());

        assertHeld(taskId);
    }

    private static LoopResult saysDone() {
        return new AskUser(AskCall.result("신청했어요.", "신청 완료", AskCall.Status.DONE));
    }

    private void apply(long taskId, LoopResult result) {
        TaskRun run = takeQueued(taskId);
        assertThat(taskRunService.start(run)).isPresent();
        assertThat(taskRunService.apply(run, result)).isTrue();
    }

    private void assertHeld(long taskId) {
        assertThat(status(taskId)).isEqualTo("EXECUTING");
        assertThat(needsReconciliation(taskId)).isTrue();
        assertThat(plans(taskId)).containsExactly("APPROVED");
        assertThat(conversation(phone).messages()).extracting(Message::type).doesNotContain(MessageType.RESULT);
        // 더 보낼 명령도, 이어서 실행할 것도 없음
        assertThat(phone.claim()).isEmpty();
        assertThat(queued(taskId)).isEmpty();
        assertThat(phone.submitted).hasSize(1);
        assertThat(commands(taskId)).filteredOn(command -> command.startsWith("CLICK")).hasSize(1);
    }

    // 승인하고 입력까지 마쳐 다음 명령이 제출인 작업
    private long submitting() {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        agentRunner.run(takeQueued(taskId));
        assertThat(phone.step()).isTrue();
        agentRunner.run(takeQueued(taskId));
        assertThat(commands(taskId).getLast()).isEqualTo(CommandType.CLICK + " PENDING -");
        return taskId;
    }
}
