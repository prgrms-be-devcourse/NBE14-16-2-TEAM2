package com.hedge.agent.tool;

// 모델이 고른 도구 하나. 입력이 규격에 맞지 않으면 만들 때 IllegalArgumentException
public sealed interface ToolCall permits SearchCall, ReadCall, ActCall, AskCall {

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
