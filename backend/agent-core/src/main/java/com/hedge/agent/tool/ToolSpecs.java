package com.hedge.agent.tool;

import java.util.Arrays;
import java.util.List;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.util.json.schema.JsonSchemaGenerator;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.cfg.CoercionAction;
import tools.jackson.databind.cfg.CoercionInputShape;
import tools.jackson.databind.json.JsonMapper;

// 모델에게 알려 줄 도구의 이름과 설명, 그리고 모델과 주고받는 JSON 변환
@Getter
@RequiredArgsConstructor
public enum ToolSpecs {

    SEARCH("search", SearchCall.class, "웹에서 찾습니다. 제목, 주소, 요약의 목록을 돌려줍니다."),

    READ("read", ReadCall.class, """
        글로 읽습니다. url을 넣으면 로그인이 필요 없는 공개 페이지의 본문을 읽고, \
        빼면 사용자의 폰에 열려 있는 지금 화면을 다시 읽습니다."""),

    ACT("act", ActCall.class, """
        사용자의 폰에 열린 화면을 조작하고, 바뀐 화면을 돌려줍니다.
        - OPEN: url을 엽니다.
        - SCROLL: direction으로 넘깁니다.
        - INPUT: 승인받은 값을 넣습니다. 채울 칸 전부를 inputs에 한 번에 고릅니다. \
        elementNo는 화면의 항목 번호, field는 승인받은 PLAN의 label입니다. 값은 보내지 않습니다.
        - CLICK: elementNo를 누릅니다."""),

    ASK("ask", AskCall.class, """
        사용자에게 묻거나, 승인받거나, 넘기거나, 결과를 알립니다. content는 채팅에 보여 줄 글입니다.
        - QUESTION: 정보가 부족하거나 골라야 할 때. 고를 것이 있으면 options에 넣습니다.
        - PLAN: 쓰기를 승인받을 때. title은 할 일, fields는 제출할 화면의 모든 칸과 넣을 값입니다. \
        이미 값이 든 칸도 넣고, label은 화면에 적힌 이름 그대로 적습니다. \
        target은 화면의 '제출 대상'을 그대로, submitNo는 마지막에 누를 버튼의 번호, reason은 제안하는 이유입니다.
        - HANDOFF: 사용자가 직접 해야 할 때. handoffReason을 고릅니다.
        - RESULT: 승인받은 일이 끝났을 때. title은 결과 한 줄, status는 성공 여부입니다.""");

    private static final JsonMapper JSON = JsonMapper.builder()
        .withCoercionConfigDefaults(config ->
            config.setCoercion(CoercionInputShape.EmptyString, CoercionAction.AsNull))
        .build();

    private static final List<ToolCallback> CALLBACKS = Arrays.stream(values()).map(ToolSpecs::toCallback).toList();

    private final String toolName;
    private final Class<? extends ToolCall> inputType;
    private final String description;

    public static List<ToolCallback> callbacks() {
        return CALLBACKS;
    }

    // 모델이 보낸 이름과 JSON을 도구 호출로 바꿈. 규격에 맞지 않으면 모델에게 알려 줄 이유를 담은 IllegalArgumentException
    public static ToolCall parse(String toolName, String arguments) {
        ToolSpecs spec = Arrays.stream(values())
            .filter(candidate -> candidate.toolName.equals(toolName))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("없는 도구입니다."));
        try {
            ToolCall call = JSON.readValue(ToolCall.hasText(arguments) ? arguments : "{}", spec.inputType);
            ToolCall.require(call != null, "입력이 필요합니다.");
            return call;
        } catch (JacksonException e) {
            throw new IllegalArgumentException(
                e.getCause() instanceof IllegalArgumentException invalid
                    ? invalid.getMessage() : "입력이 도구의 형식과 다릅니다.", e);
        }
    }

    public static String nameOf(ToolCall call) {
        return switch (call) {
            case SearchCall ignored -> SEARCH.toolName;
            case ReadCall ignored -> READ.toolName;
            case ActCall ignored -> ACT.toolName;
            case AskCall ignored -> ASK.toolName;
        };
    }

    public static String toJson(Object value) {
        return JSON.writeValueAsString(value);
    }

    private ToolCallback toCallback() {
        ToolDefinition definition = ToolDefinition.builder()
            .name(toolName)
            .description(description)
            .inputSchema(JsonSchemaGenerator.generateForType(inputType))
            .build();
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return definition;
            }

            // 폰과 사용자를 기다려야 해서 Spring AI가 대신 실행하지 않음. 실행은 루프와 워커가 함
            @Override
            public String call(String toolInput) {
                throw new UnsupportedOperationException("도구는 에이전트 루프가 실행합니다.");
            }
        };
    }
}
