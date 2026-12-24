package com.hedge.api.task;

import com.hedge.task.Conversation;
import com.hedge.task.MessageRole;
import com.hedge.task.MessageType;
import com.hedge.task.TaskStatus;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;

public record MessagesResponse(boolean hasMore, List<Message> messages, List<ActiveTask> activeTasks) {

    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

    public record Message(
        Long id, Long taskId, MessageRole role, MessageType type, String content, Map<String, Object> payload,
        OffsetDateTime createdAt
    ) {
    }

    public record ActiveTask(
        Long taskId, TaskStatus status, Integer planVersion, Long pendingMessageId, OffsetDateTime expiresAt,
        boolean reconciliationRequired
    ) {
    }

    static MessagesResponse from(Conversation conversation) {
        return new MessagesResponse(
            conversation.hasMore(),
            conversation.messages().stream()
                .map(m -> new Message(
                    m.id(), m.taskId(), m.role(), m.type(), m.content(), m.payload(), toKoreanTime(m.createdAt())))
                .toList(),
            conversation.activeTasks().stream()
                .map(t -> new ActiveTask(
                    t.taskId(), t.status(), t.planVersion(), t.pendingMessageId(), toKoreanTime(t.expiresAt()),
                    t.reconciliationRequired()))
                .toList());
    }

    // API의 시각은 한국 시간, 초 단위
    private static OffsetDateTime toKoreanTime(Instant time) {
        return time == null ? null : time.truncatedTo(ChronoUnit.SECONDS).atZone(KOREA).toOffsetDateTime();
    }
}
