package com.hedge.agent.tool;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hedge.agent.tool.ActCall.Input;
import com.hedge.agent.tool.AskCall.Field;
import com.hedge.agent.tool.AskCall.HandoffReason;
import com.hedge.agent.tool.AskCall.Status;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class ToolCallTest {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    @DisplayName("모델이 보낸 JSON을 필요한 항목만으로 읽음")
    void readsModelJson() {
        assertThat(json.readValue("{\"query\":\"백엔드 모임\"}", SearchCall.class))
                .isEqualTo(new SearchCall("백엔드 모임"));
        assertThat(json.readValue("{}", ReadCall.class).onPhone()).isTrue();
        assertThat(json.readValue("{\"url\":\"https://example.com\"}", ReadCall.class).onPhone()).isFalse();
        assertThat(json.readValue(
                "{\"type\":\"INPUT\",\"inputs\":[{\"elementNo\":1,\"field\":\"이름\"},{\"elementNo\":2,\"field\":\"날짜\"}]}",
                ActCall.class))
                .isEqualTo(ActCall.input(List.of(new Input(1, "이름"), new Input(2, "날짜"))));
        assertThat(json.readValue("{\"type\":\"CLICK\",\"elementNo\":3}", ActCall.class)).isEqualTo(ActCall.click(3));
        assertThat(json.readValue(
                "{\"type\":\"HANDOFF\",\"content\":\"직접 로그인해 주세요\",\"handoffReason\":\"LOGIN\"}", AskCall.class))
                .isEqualTo(AskCall.handoff("직접 로그인해 주세요", HandoffReason.LOGIN));
    }

    @Test
    @DisplayName("제안은 JSON으로 바꿨다가 읽어도 같음")
    void planSurvivesJsonRoundTrip() {
        AskCall plan = AskCall.plan(
                "이렇게 보낼까요?", "제목", List.of(new Field("이름", "김민수"), new Field("동의", "선택함")), "대상", 3, "이유");

        assertThat(json.readValue(json.writeValueAsString(plan), AskCall.class)).isEqualTo(plan);
    }

    @Test
    @DisplayName("쓰지 않는 항목이 빈 문자열이면 없는 것으로 봄")
    void treatsBlankAsMissing() {
        assertThat(json.readValue("{\"url\":\"\"}", ReadCall.class).onPhone()).isTrue();
        assertThat(json.readValue("{\"type\":\"CLICK\",\"url\":\"\",\"elementNo\":3}", ActCall.class))
                .isEqualTo(ActCall.click(3));
        assertThat(json.readValue(
                "{\"type\":\"QUESTION\",\"content\":\"언제로 할까요?\",\"title\":\"\",\"target\":\"\",\"reason\":\" \"}",
                AskCall.class))
                .isEqualTo(AskCall.question("언제로 할까요?", List.of()));
    }

    @Test
    @DisplayName("규격에 맞지 않는 JSON은 읽을 때 거절함")
    void rejectsInvalidJson() {
        assertThatThrownBy(() -> json.readValue("{\"type\":\"OPEN\"}", ActCall.class))
                .isInstanceOf(JacksonException.class)
                .hasMessageContaining("url은 OPEN에만 필요합니다.");
    }

    @Test
    @DisplayName("act는 종류에 맞는 항목만 받고 같은 칸을 두 번 받지 않음")
    void validatesAct() {
        assertThatIllegalArgumentException().isThrownBy(() -> ActCall.input(List.of()));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> ActCall.input(List.of(new Input(1, "이름"), new Input(1, "날짜"))));
        assertThatIllegalArgumentException().isThrownBy(
                () -> new ActCall(ActCall.Type.CLICK, "https://example.com", null, 3, null));
    }

    @Test
    @DisplayName("ask는 종류에 맞는 항목만 받고 제안의 항목 이름은 겹치지 않음")
    void validatesAsk() {
        assertThat(AskCall.plan("삭제할까요?", "글 삭제", List.of(), "공지", 4, null).fields()).isEmpty();
        assertThatIllegalArgumentException().isThrownBy(() -> AskCall.plan(
                "보낼까요?", "제목", List.of(new Field("이름", "가"), new Field("이름", "나")), null, 3, null));
        assertThatIllegalArgumentException()
                .isThrownBy(() -> AskCall.plan("보낼까요?", "가".repeat(201), List.of(), null, 3, null));
        assertThatIllegalArgumentException().isThrownBy(() -> AskCall.result("끝났어요", "결과", null));
        assertThatIllegalArgumentException().isThrownBy(() -> AskCall.result("끝났어요", null, Status.DONE));
    }
}
