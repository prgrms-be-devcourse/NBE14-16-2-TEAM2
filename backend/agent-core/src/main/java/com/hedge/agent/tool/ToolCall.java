package com.hedge.agent.tool;

// 모델이 고른 도구 하나. 입력이 규격에 맞지 않으면 만들 때 IllegalArgumentException
// JSON으로 읽을 때는 Jackson이 ValueInstantiationException으로 감싸므로 JacksonException을 잡아야 함
// 모델이 보낸 JSON은 enum 항목의 빈 문자열까지 처리하는 ToolSpecs.parse로 읽음
// @Nullable이 없는 항목은 모델에게 필수로 알려짐
public sealed interface ToolCall permits SearchCall, ReadCall, ActCall, AskCall {

    static void require(boolean condition, String message) {
        if (!condition) {
            throw new IllegalArgumentException(message);
        }
    }

    static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }

    // 모델이 쓰지 않는 항목을 빈 문자열로 채우는 경우가 있어 없는 것으로 봄
    static String blankToNull(String value) {
        return hasText(value) ? value : null;
    }
}
