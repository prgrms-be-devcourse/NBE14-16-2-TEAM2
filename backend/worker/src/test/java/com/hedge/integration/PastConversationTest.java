package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.loop.PastMessages;
import com.hedge.agent.loop.PastMessages.PastMessage;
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
            .containsKeys("title", "targetUrl", "fields", "status").doesNotContainKeys("planVersion", "snapshot");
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

    private long ask(PracticePhone phone, String request) {
        return taskService.create(phone.userId, phone.deviceId, request).taskId();
    }
}
