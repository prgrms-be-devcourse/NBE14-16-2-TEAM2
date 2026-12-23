package com.hedge.agent.model;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class FakeChatModelTest {

    @Test
    @DisplayName("ChatClient로 호출하면 마지막 메시지를 되돌려 줌")
    void echoesLastMessage() {
        ChatClient client = ChatClient.create(new FakeChatModel());

        String answer = client.prompt().system("규칙").user("모임 신청해 줘").call().content();

        assertThat(answer).isEqualTo(FakeChatModel.PREFIX + "모임 신청해 줘");
    }
}
