package com.hedge.task;

import com.hedge.agent.tool.AskCall;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

// 사용자의 답을 기다리는 카드. 승인 카드(PLAN)는 여기서 만들지 않음
// payload에서 MessageType의 공개 항목이 아닌 것은 서버 내부용으로, 앱에 보내지 않고 답을 처리할 때 다시 읽음
public record Card(MessageType type, String content, Map<String, Object> payload) {

    private record Option(String id, String label) {
    }

    public static Card question(String content, List<String> labels) {
        List<Option> options = IntStream.range(0, labels.size())
            .mapToObj(i -> new Option(String.valueOf(i + 1), labels.get(i)))
            .toList();
        return new Card(MessageType.QUESTION, content, Map.of("options", options));
    }

    public static Card handoff(String content, AskCall.HandoffReason reason, String siteOrigin) {
        return new Card(MessageType.HANDOFF, content, Map.of(
            "reason", reason,
            "siteOrigin", siteOrigin,
            "options", List.of(new Option("CONTINUE", "계속"))));
    }

    public Card {
        if (type == MessageType.TEXT || type == MessageType.PLAN || type == MessageType.RESULT) {
            throw new IllegalArgumentException("답을 기다리는 카드가 아닙니다: " + type);
        }
    }

    // 저장된 카드에서만 사용. 새로 만든 카드의 선택지는 아직 Map이 아님
    Optional<String> findOptionLabel(String optionId) {
        return options().stream().filter(option -> option.get("id").equals(optionId))
            .map(option -> (String) option.get("label")).findFirst();
    }

    List<String> optionLabels() {
        return options().stream().map(option -> (String) option.get("label")).toList();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> options() {
        return (List<Map<String, Object>>) payload.get("options");
    }
}
