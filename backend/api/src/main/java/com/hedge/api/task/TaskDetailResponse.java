package com.hedge.api.task;

import com.hedge.task.MessageRole;
import com.hedge.task.MessageType;
import com.hedge.task.TaskDetail;
import com.hedge.task.TaskSource;
import com.hedge.task.TaskStatus;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

public record TaskDetailResponse(
    Long taskId, TaskStatus status, TaskSource source, Integer planVersion, Long pendingMessageId,
    OffsetDateTime expiresAt, boolean reconciliationRequired, String failReason, List<Message> messages
) {

    // 모두 한 작업의 메시지라 taskId는 넣지 않음
    public record Message(
        Long id, MessageRole role, MessageType type, String content, Map<String, Object> payload,
        OffsetDateTime createdAt
    ) {
    }

    static TaskDetailResponse from(TaskDetail task) {
        return new TaskDetailResponse(
            task.taskId(), task.status(), task.source(), task.planVersion(), task.pendingMessageId(),
            MessagesResponse.toKoreanTime(task.expiresAt()), task.reconciliationRequired(), task.failReason(),
            task.messages().stream()
                .map(m -> new Message(
                    m.id(), m.role(), m.type(), m.content(), m.payload(), MessagesResponse.toKoreanTime(m.createdAt())))
                .toList());
    }
}
