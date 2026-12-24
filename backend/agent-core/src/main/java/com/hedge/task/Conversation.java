package com.hedge.task;

import java.time.Instant;
import java.util.List;
import java.util.Map;

// 같은 순간에 읽은 대화와 진행 중인 작업. 메시지는 오래된 것부터
public record Conversation(boolean hasMore, List<Message> messages, List<ActiveTask> activeTasks) {

    // payload는 앱에 공개하는 항목만. TEXT면 null
    public record Message(
        long id, long taskId, MessageRole role, MessageType type, String content, Map<String, Object> payload,
        Instant createdAt
    ) {
    }

    public record ActiveTask(
        long taskId, TaskStatus status, Integer planVersion, Long pendingMessageId, Instant expiresAt,
        boolean reconciliationRequired
    ) {
    }
}
