package com.hedge.agent.tool;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 폰의 화면 조작. 모델은 칸과 항목 이름만 고르고 값은 보내지 않음.
 *
 * <p>서버가 채우는 것: 승인된 제안에서 꺼낸 값, 제출 직전에 비교할 값, 쓰기인지, planVersion, siteOrigin, screenCommandId.
 *
 * @param url       OPEN에서만 사용
 * @param direction SCROLL에서만 사용
 * @param elementNo CLICK에서만 사용. 화면 글에 적힌 항목 번호
 * @param inputs    INPUT에서만 사용. 지금 화면에서 채울 칸 전부를 한 번에 고름
 */
public record ActCall(
        Type type,
        @Nullable String url,
        @Nullable Direction direction,
        @Nullable Integer elementNo,
        @Nullable List<Input> inputs) implements ToolCall {

    public enum Type { OPEN, SCROLL, INPUT, CLICK }

    public enum Direction { UP, DOWN }

    // field는 승인된 제안의 항목 이름(AskCall.Field의 label)
    public record Input(Integer elementNo, String field) {

        public Input {
            ToolCall.require(elementNo != null, "inputs의 elementNo가 필요합니다.");
            ToolCall.require(ToolCall.hasText(field), "inputs의 field가 필요합니다.");
        }
    }

    public ActCall {
        url = ToolCall.blankToNull(url);
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
        ToolCall.require(type != null, "type이 필요합니다.");
        ToolCall.require((type == Type.OPEN) == (url != null), "url은 OPEN에만 필요합니다.");
        ToolCall.require((type == Type.SCROLL) == (direction != null), "direction은 SCROLL에만 필요합니다.");
        ToolCall.require((type == Type.CLICK) == (elementNo != null), "elementNo는 CLICK에만 필요합니다.");
        ToolCall.require((type == Type.INPUT) == !inputs.isEmpty(), "inputs는 INPUT에만 필요합니다.");
        ToolCall.require(inputs.stream().map(Input::elementNo).distinct().count() == inputs.size(),
                "같은 칸을 두 번 고를 수 없습니다.");
    }

    public static ActCall open(String url) {
        return new ActCall(Type.OPEN, url, null, null, null);
    }

    public static ActCall scroll(Direction direction) {
        return new ActCall(Type.SCROLL, null, direction, null, null);
    }

    public static ActCall input(List<Input> inputs) {
        return new ActCall(Type.INPUT, null, null, null, inputs);
    }

    public static ActCall click(int elementNo) {
        return new ActCall(Type.CLICK, null, null, elementNo, null);
    }
}
