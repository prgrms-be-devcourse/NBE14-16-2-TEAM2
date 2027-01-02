package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.loop.PastMessages;
import com.hedge.agent.loop.PastMessages.PastMessage;
import com.hedge.agent.tool.ToolSpecs;
import com.hedge.browser.permission.SitePermissionCard;
import com.hedge.task.Conversation.Message;
import com.hedge.task.MessageType;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// 이전 대화를 실제 DB에서 읽어 루프에 전달
class PastConversationTest extends IntegrationTestSupport {

    private static final String POINTING = "아까 그 페이지 다시 열어 줘";

    @Autowired
    PastMessages pastMessages;

    @Test
    @DisplayName("신청을 마친 뒤 아까 그 페이지를 가리키면 같은 사이트를 열고, 이전 승인으로 다시 쓰지는 않음")
    void continuesFromPastTask() {
        PracticePhone phone = newPhone();
        allowSite(phone.userId);
        long first = requestUntilPlan(phone);
        approve(phone, first, 1);
        drive(phone, first);
        assertThat(status(first)).isEqualTo("COMPLETED");

        long second = ask(phone, POINTING);
        drive(phone, second);

        assertThat(commands(second)).containsOnly("OPEN DONE -");
        assertThat(phone.submitted).hasSize(1);
        assertThat(pastMessages.findBefore(second)).extracting(PastMessage::from)
            .containsExactly("USER", "AGENT", "AGENT");
        assertThat(pastMessages.findBefore(second).getLast().card())
            .containsOnlyKeys("title", "targetUrl", "status").containsEntry("status", "DONE");
    }

    @Test
    @DisplayName("신청할 때 넣은 값은 아무리 길어도 넘기지 않아 이전 대화가 사라지지 않음")
    void excludesSubmittedValues() {
        PracticePhone phone = newPhone();
        allowSite(phone.userId);
        long first = ask(phone, PracticePhone.FORM + " 에서 신청해 줘.");
        String longValue = "값".repeat(8_000);
        phone.values.put("이름", longValue);
        drive(phone, first);
        assertThat(conversation(phone).messages().getLast().payload().toString()).contains(longValue);

        assertThat(pastMessages.findBefore(ask(phone, POINTING))).hasSize(2)
            .last().satisfies(plan -> assertThat(plan.toString()).contains(PracticePhone.FORM).doesNotContain("값값"));
    }

    @Test
    @DisplayName("거절한 제안에는 상태가 없어 끝난 일과 구분됨")
    void rejectedPlanHasNoStatus() {
        PracticePhone phone = newPhone();
        allowSite(phone.userId);
        long first = requestUntilPlan(phone);
        approvalService.reject(phone.userId, phone.deviceId, first, 1, null);

        assertThat(pastMessages.findBefore(ask(phone, POINTING))).last()
            .satisfies(plan -> assertThat(plan.card()).containsOnlyKeys("title", "targetUrl"));
    }

    @Test
    @DisplayName("처음 여는 사이트를 허용한 뒤에도 사이트의 첫 화면이 아니라 열었던 페이지를 다시 엶")
    void reopensPageAfterPermission() {
        PracticePhone phone = newPhone();
        long first = ask(phone, PracticePhone.NOTICE + " 열어 줘");
        drive(phone, first);
        answer(phone, first, SitePermissionCard.ALLOW);
        drive(phone, first);
        phone.url = null;

        drive(phone, ask(phone, POINTING));

        assertThat(phone.url).isEqualTo(PracticePhone.NOTICE);
    }

    @Test
    @DisplayName("다른 사용자의 대화와 나중에 시작한 작업의 대화는 들어가지 않음")
    void excludesOthersAndLaterMessages() {
        PracticePhone other = newPhone();
        ask(other, PracticePhone.FORM + " 비밀 요청");
        PracticePhone phone = newPhone();
        long first = ask(phone, "안녕");
        long second = ask(phone, POINTING);

        assertThat(pastMessages.findBefore(first)).isEmpty();
        assertThat(pastMessages.findBefore(second)).extracting(PastMessage::content).containsExactly("안녕");

        drive(phone, second);
        assertThat(commands(second)).isEmpty();
        assertThat(conversation(phone).messages()).last().extracting(Message::type).isEqualTo(MessageType.QUESTION);
    }

    @Test
    @DisplayName("최근 20개까지, 메시지 하나는 1,000자까지, 모두 합쳐 8,000자까지만 전달. 오래된 것부터 버림")
    void limitsLength() {
        PracticePhone phone = newPhone();
        for (int i = 1; i <= 21; i++) {
            ask(phone, "요청 " + i);
        }
        assertThat(pastMessages.findBefore(ask(phone, POINTING))).extracting(PastMessage::content)
            .hasSize(20).startsWith("요청 2").endsWith("요청 21");

        for (int i = 0; i < 9; i++) {
            ask(phone, "가".repeat(1_500));
        }
        List<PastMessage> past = pastMessages.findBefore(ask(phone, POINTING));
        assertThat(past).hasSize(7).allSatisfy(message -> assertThat(message.content()).hasSize(1_000));
    }

    @Test
    @DisplayName("길이는 따옴표와 줄바꿈이 늘어난 JSON으로 재고, 이모지는 반으로 자르지 않음")
    void limitsJsonLength() {
        PracticePhone phone = newPhone();
        for (int i = 0; i < 9; i++) {
            ask(phone, "\"\n".repeat(499) + "가😀");
        }

        List<PastMessage> past = pastMessages.findBefore(ask(phone, POINTING));

        assertThat(past).hasSize(3)
            .allSatisfy(message -> assertThat(message.content()).hasSize(999).endsWith("가"));
        assertThat(ToolSpecs.toJson(past)).hasSizeLessThanOrEqualTo(8_000);
    }

    private long ask(PracticePhone phone, String request) {
        return taskService.create(phone.userId, phone.deviceId, request).taskId();
    }
}
