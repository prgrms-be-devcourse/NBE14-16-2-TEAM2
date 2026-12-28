package com.hedge.task;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 사용자의 답이 어느 카드의 답인지. 답 메시지(TEXT)의 payload에 넣는 서버 내부용 정보로, TEXT의 payload는 앱에 보내지 않음.
 *
 * @param messageId 답한 카드
 * @param optionId  고른 선택지. 직접 적은 답이면 null
 */
record CardReply(long messageId, String optionId) {

    private static final String KEY = "reply";

    Map<String, Object> toPayload() {
        Map<String, Object> reply = new HashMap<>();
        reply.put("messageId", messageId);
        reply.put("optionId", optionId);
        return Map.of(KEY, reply);
    }

    // 카드의 답이 아닌 메시지면 빈 값
    static Optional<CardReply> of(TaskMessage message) {
        return message.getRole() == MessageRole.USER && message.getPayload() != null
            && message.getPayload().get(KEY) instanceof Map<?, ?> reply
            ? Optional.of(new CardReply(((Number) reply.get("messageId")).longValue(), (String) reply.get("optionId")))
            : Optional.empty();
    }
}
