package com.hedge.task;

import com.hedge.task.approval.ApprovalRejection;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class ApprovalRejectionAdapter implements ApprovalRejection {

    private final TaskRepository taskRepository;
    private final PlannedActionRepository plannedActionRepository;
    private final MessageWriter messageWriter;
    private final TaskScreens taskScreens;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void reject(long taskId, long planId, long deviceId, String reason) {
        Task task = taskRepository.findByIdForUpdate(taskId).orElseThrow();
        if (plannedActionRepository.reject(planId) != 1) {
            throw new IllegalStateException("Plan changed without the task lock: " + planId);
        }
        task.assignDevice(deviceId);
        task.moveTo(TaskStatus.REJECTED);
        taskRepository.flush();
        taskRepository.cancelPendingCommands(taskId, Instant.now());
        taskScreens.clear(taskId);
        if (reason != null) { // 따로 저장할 컬럼이 없어 사용자가 한 말로 대화에 남김
            messageWriter.write(task, MessageRole.USER, MessageType.TEXT, reason, null);
        }
    }
}
