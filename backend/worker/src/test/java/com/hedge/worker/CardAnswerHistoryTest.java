package com.hedge.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult.Answered;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.ToolStep;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.UserReply;
import com.hedge.task.TaskStatus;
import com.hedge.task.approval.WriteDecision;
import com.hedge.task.approval.WriteGate;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CardAnswerHistoryTest extends WaitingTaskTestSupport {

    private static final AskCall HANDOFF = AskCall.handoff("직접 로그인해 주세요.", AskCall.HandoffReason.LOGIN);

    @Autowired
    WriteGate writeGate;

    @Test
    @DisplayName("글이 똑같은 질문이 반복돼도 카드마다 자기 답과 함께 물어본 순서로 루프에 전달")
    void restoresRepeatedQuestions() {
        answer(ask(QUESTION), "2", null);
        answer(ask(QUESTION), null, "토요일로 바꿔 줘");
        answer(ask(HANDOFF), "CONTINUE", null);

        LoopInput input = run(new Answered("끝"));

        assertThat(input.history()).containsExactly(
            new ToolStep(QUESTION, replied(UserReply.Type.ANSWERED, "1월 11일")),
            new ToolStep(QUESTION, replied(UserReply.Type.ANSWERED, "토요일로 바꿔 줘")),
            new ToolStep(HANDOFF, replied(UserReply.Type.CONTINUED, null)));
    }

    @Test
    @DisplayName("승인과 카드의 답이 섞여도 끝난 순서대로 전달하고, 아직 답하지 않은 카드는 넣지 않음")
    void mixesWithApprovals() {
        answer(ask(QUESTION), "1", null);
        ask(PLAN);
        approve();
        LoopInput executing = run(new AskUser(HANDOFF));

        assertThat(executing.history()).extracting(step -> ((UserReply) step.result().data()).type())
            .containsExactly(UserReply.Type.ANSWERED, UserReply.Type.APPROVED);
    }

    @Test
    @DisplayName("[계속]을 눌러 이어 가도 이전 승인으로는 입력하거나 제출할 수 없고, 제출하지 않은 채 완료로 끝낼 수도 없음")
    void doesNotReuseApproval() {
        ask(PLAN);
        approve();
        long cardId = ask(HANDOFF);
        assertThat(detail().status()).isEqualTo(TaskStatus.AWAITING_INPUT);

        answer(cardId, "CONTINUE", null);

        assertThat(detail().status()).isEqualTo(TaskStatus.PLANNING);
        for (ActCall write : List.of(ActCall.click(3), ActCall.input(List.of(new ActCall.Input(1, "이름"))))) {
            assertThat(authorize(write)).isEqualTo(new WriteDecision.Denied(ToolErrorCode.NOT_APPROVED));
        }
        run(new Answered("신청했어요!"));
        assertThat(detail().status()).isEqualTo(TaskStatus.FAILED);
        assertThat(detail().messages().getLast().content()).doesNotContain("신청했어요!");
    }

    @Test
    @DisplayName("반영 여부를 모르는 작업은 사용자가 답해도 확인 상태를 유지하고 성공이나 실패로 끝내지 않음")
    void keepsReconciliation() {
        ask(PLAN);
        approve();
        long cardId = ask(QUESTION);
        jdbcClient.sql("UPDATE tasks SET reconciliation_required = TRUE WHERE id = ?").param(taskId).update();

        answer(cardId, null, "신청된 것 같아");

        assertThat(detail().reconciliationRequired()).isTrue();
        run(new Answered("신청이 끝났어요!"));
        assertThat(detail().status()).isEqualTo(TaskStatus.PLANNING);
        assertThat(detail().reconciliationRequired()).isTrue();
        assertThat(planStatuses()).containsExactly("APPROVED");
    }

    @Test
    @DisplayName("고른 선택지에 적힌 주소는 모델이 지은 글이라 승인 없이 열지 않고, 사용자가 직접 적은 주소는 엶")
    void doesNotTrustOptionAsUserText() {
        String url = ORIGIN + "/apply?name=kim";
        browser.screen = null;

        answer(ask(AskCall.question("어디를 열까요?", List.of(url))), "1", null);
        assertThat(authorize(ActCall.open(url))).isEqualTo(new WriteDecision.Denied(ToolErrorCode.NOT_APPROVED));

        answer(ask(QUESTION), null, url + " 열어 줘");
        assertThat(authorize(ActCall.open(url))).isEqualTo(new WriteDecision.Read());
    }

    private WriteDecision authorize(ActCall call) {
        return transactionTemplate.execute(status -> writeGate.authorize(taskId, call));
    }

    private static ToolResult replied(UserReply.Type type, String content) {
        return ToolResult.success(new UserReply(type, content));
    }
}
