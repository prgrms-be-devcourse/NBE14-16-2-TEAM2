package com.hedge.agent.tool;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * 사용자에게 묻기, 승인받기, 넘기기, 결과 알리기. 종류의 이름은 채팅 카드와 같음.
 *
 * <p>사이트 허용 카드(SITE_PERMISSION)는 모델이 아니라 서버가 만듦.
 *
 * @param content       채팅에 보여 줄 글
 * @param options       QUESTION의 선택지. 직접 적게 하려면 비움
 * @param title         PLAN은 할 일, RESULT는 결과 한 줄
 * @param fields        PLAN에서 보낼 값 전부. 화면에 이미 들어 있던 값도 포함
 * @param target        PLAN의 제출 대상. 화면의 '(제출 대상: …)'에 적힌 글 그대로. 적혀 있지 않으면 PLAN 대신 HANDOFF로 넘김
 * @param submitNo      PLAN이 승인되면 마지막에 누를 항목 번호. 제안할 때의 화면 기준이고, 누르기 전에 서버가 이름과 대상까지 비교함.
 *                      지금 화면에 없으면 null이고, 그때는 승인받아도 버튼을 누를 수 없어 새 PLAN이 필요함
 * @param reason        PLAN을 제안하는 이유. 없으면 null
 * @param handoffReason HANDOFF의 이유
 * @param status        RESULT의 성공 여부
 */
public record AskCall(
        Type type,
        String content,
        @Nullable List<String> options,
        @Nullable String title,
        @Nullable List<Field> fields,
        @Nullable String target,
        @Nullable Integer submitNo,
        @Nullable String reason,
        @Nullable HandoffReason handoffReason,
        @Nullable Status status) implements ToolCall {

    public enum Type { QUESTION, PLAN, HANDOFF, RESULT }

    public enum HandoffReason { LOGIN, VERIFICATION, CAPTCHA, PAYMENT, BLOCKED }

    public enum Status { DONE, FAILED }

    // planned_actions의 컬럼 길이
    private static final int MAX_TITLE = 200;
    private static final int MAX_REASON = 500;

    // label은 화면에 적힌 항목 이름 그대로. 제출 직전에 화면과 비교함
    // 한 제안 안에서 겹칠 수 없음. 이름이 같은 칸을 채워야 하면 PLAN 대신 HANDOFF로 넘김
    public record Field(String label, String value) {

        public Field {
            ToolCall.require(ToolCall.hasText(label), "fields의 label이 필요합니다.");
            ToolCall.require(value != null, "fields의 value가 필요합니다.");
        }
    }

    public AskCall {
        title = ToolCall.blankToNull(title);
        target = ToolCall.blankToNull(target);
        reason = ToolCall.blankToNull(reason);
        options = options == null ? List.of() : List.copyOf(options);
        fields = fields == null ? List.of() : List.copyOf(fields);
        ToolCall.require(type != null, "type이 필요합니다.");
        ToolCall.require(ToolCall.hasText(content), "content가 필요합니다.");
        ToolCall.require(options.isEmpty() || type == Type.QUESTION, "options는 QUESTION에만 넣을 수 있습니다.");
        ToolCall.require((type == Type.PLAN || type == Type.RESULT) == (title != null),
                "title은 PLAN과 RESULT에만 필요합니다.");
        ToolCall.require(title == null || title.length() <= MAX_TITLE, "title은 200자까지입니다.");
        ToolCall.require(type == Type.PLAN || (fields.isEmpty() && target == null && submitNo == null && reason == null),
                "fields, target, submitNo, reason은 PLAN에만 넣을 수 있습니다.");
        ToolCall.require(fields.stream().map(Field::label).distinct().count() == fields.size(),
                "fields의 label은 겹칠 수 없습니다.");
        ToolCall.require(reason == null || reason.length() <= MAX_REASON, "reason은 500자까지입니다.");
        ToolCall.require((type == Type.HANDOFF) == (handoffReason != null), "handoffReason은 HANDOFF에만 필요합니다.");
        ToolCall.require((type == Type.RESULT) == (status != null), "status는 RESULT에만 필요합니다.");
    }

    public static AskCall question(String content, List<String> options) {
        return new AskCall(Type.QUESTION, content, options, null, null, null, null, null, null, null);
    }

    public static AskCall plan(
            String content, String title, List<Field> fields, String target, Integer submitNo, String reason) {
        return new AskCall(Type.PLAN, content, null, title, fields, target, submitNo, reason, null, null);
    }

    public static AskCall handoff(String content, HandoffReason reason) {
        return new AskCall(Type.HANDOFF, content, null, null, null, null, null, null, reason, null);
    }

    public static AskCall result(String content, String title, Status status) {
        return new AskCall(Type.RESULT, content, null, title, null, null, null, null, null, status);
    }
}
