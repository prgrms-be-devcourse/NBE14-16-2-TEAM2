package com.hedge.agent.model;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// 설정이 없으면 항상 가짜 모델. 실제 모델은 팀이 공급자와 예산을 승인한 뒤 추가
@Configuration
public class ChatModelConfig {

    @Bean
    @ConditionalOnProperty(name = "hedge.llm.provider", havingValue = "fake", matchIfMissing = true)
    public ChatModel fakeChatModel() {
        return new FakeChatModel();
    }
}
