package com.hedge.browser.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.tool.ActCall;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class CommandPayloadTest {

    private static final String SITE = "https://example.com";
    private static final ActCall.Input NAME = new ActCall.Input(1, "이름");
    private static final ActCall.Input DATE = new ActCall.Input(2, "참석 날짜");
    private static final SubmissionTarget TARGET = new SubmissionTarget(SITE + "/apply", "POST", "모임");

    @Test
    @DisplayName("종류와 읽기, 쓰기에 맞는 항목만 있으면 통과")
    void acceptsMatchingFields() {
        assertThat(CommandPayload.open(SITE, SITE + "/apply").isValidFor(CommandType.OPEN, false)).isTrue();
        assertThat(CommandPayload.read(SITE).isValidFor(CommandType.READ, false)).isTrue();
        assertThat(CommandPayload.scroll(SITE, ActCall.Direction.DOWN).isValidFor(CommandType.SCROLL, false)).isTrue();
        assertThat(CommandPayload.link(SITE, 1, 2).isValidFor(CommandType.CLICK, false)).isTrue();
        assertThat(CommandPayload.input(SITE, 1, 1, List.of(NAME, DATE)).isValidFor(CommandType.INPUT, true)).isTrue();
        assertThat(CommandPayload.submit(SITE, 1, 1, 3, List.of(NAME), TARGET).isValidFor(CommandType.CLICK, true))
            .isTrue();
    }

    @Test
    @DisplayName("다른 사이트를 여는 OPEN, 읽기로 표시한 입력과 제출, 대상이 없는 쓰기 클릭은 거절")
    void rejectsUnsafeCommands() {
        assertThat(CommandPayload.open(SITE, "https://evil.test").isValidFor(CommandType.OPEN, false)).isFalse();
        assertThat(CommandPayload.open(SITE + "/path", SITE).isValidFor(CommandType.OPEN, false)).isFalse();
        assertThat(CommandPayload.input(SITE, 1, 1, List.of(NAME)).isValidFor(CommandType.INPUT, false)).isFalse();
        assertThat(CommandPayload.submit(SITE, 1, 1, 3, List.of(NAME), TARGET).isValidFor(CommandType.CLICK, false))
            .isFalse();
        assertThat(CommandPayload.submit(SITE, 1, 1, 3, List.of(NAME), null).isValidFor(CommandType.CLICK, true))
            .isFalse();
        assertThat(CommandPayload.link(SITE, 1, 2).isValidFor(CommandType.CLICK, true)).isFalse();
        assertThat(CommandPayload.read(SITE).isValidFor(CommandType.READ, true)).isFalse();
    }
}
