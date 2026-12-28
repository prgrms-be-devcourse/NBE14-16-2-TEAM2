package com.hedge.task;

import com.hedge.task.Conversation.Message;
import java.time.Instant;
import java.util.List;

/**
 * 같은 순간에 읽은 작업 하나와 메시지. 메시지는 오래된 것부터.
 *
 * @param planVersion 아직 유효한 제안의 버전. 없으면 null
 */
public record TaskDetail(
    long taskId, TaskStatus status, TaskSource source, Integer planVersion, Long pendingMessageId, Instant expiresAt,
    boolean reconciliationRequired, String failReason, List<Message> messages
) {
}
