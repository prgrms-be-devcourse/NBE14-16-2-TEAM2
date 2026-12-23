package com.hedge.agent.model;

import java.util.List;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

// 비용이 들지 않는 가짜 모델. 마지막 메시지를 그대로 되돌려 줌
// 도구 호출 흉내는 에이전트 루프를 만들 때 A가 추가
public class FakeChatModel implements ChatModel {

    static final String PREFIX = "[가짜 응답] ";

    @Override
    public ChatResponse call(Prompt prompt) {
        String answer = PREFIX + prompt.getLastUserOrToolResponseMessage().getText();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(answer))));
    }
}
