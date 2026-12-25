package com.hedge.browser.command;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class ResultErrorCodeTest {

    @Test
    @DisplayName("모두 에이전트의 오류 코드와 이름이 같아 다른 뜻으로 바뀌지 않고 전달됨")
    void matchesToolErrorCode() {
        assertThat(ResultErrorCode.values()).hasSize(8)
            .allSatisfy(code -> assertThat(code.toToolError().name()).isEqualTo(code.name()));
    }
}
