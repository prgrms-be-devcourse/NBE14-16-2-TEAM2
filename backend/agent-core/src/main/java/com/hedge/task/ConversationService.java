package com.hedge.task;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.task.Conversation.ActiveTask;
import com.hedge.task.Conversation.Message;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ConversationService {

    private final TaskRepository taskRepository;
    private final TaskMessageRepository messageRepository;
    private final PlannedActionRepository plannedActionRepository;

    // before와 after가 모두 null이면 가장 최근 메시지. 카드와 activeTasks가 어긋나지 않게 한 시점의 데이터만 읽음
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Conversation find(Long userId, Long before, Long after, int limit) {
        if (before != null && after != null) {
            throw new BusinessException(CommonErrorCode.INVALID_INPUT);
        }
        List<TaskMessage> found = findMessages(userId, before, after, Limit.of(limit + 1));
        boolean hasMore = found.size() > limit;
        List<TaskMessage> page = hasMore ? found.subList(0, limit) : found;
        return new Conversation(
            hasMore,
            (after == null ? page.reversed() : page).stream().map(this::toMessage).toList(),
            findActiveTasks(userId));
    }

    // after보다 새로운 메시지만. null이면 전체. 다른 사용자의 작업은 없는 작업과 같음
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public TaskDetail findTask(Long userId, Long taskId, Long after) {
        Task task = taskRepository.findByIdAndUserId(taskId, userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        List<Message> messages = messageRepository
            .findByTaskIdAndIdGreaterThanOrderById(taskId, after == null ? 0L : after).stream()
            .map(this::toMessage).toList();
        return new TaskDetail(
            task.getId(), task.getStatus(), task.getSource(), findPlanVersions(List.of(task)).get(taskId),
            task.getPendingMessageId(), task.getExpiresAt(), task.isReconciliationRequired(), task.getFailReason(),
            messages);
    }

    private List<TaskMessage> findMessages(Long userId, Long before, Long after, Limit limit) {
        if (after != null) {
            return messageRepository.findByUserIdAndIdGreaterThanOrderByIdAsc(userId, after, limit);
        }
        return before != null
            ? messageRepository.findByUserIdAndIdLessThanOrderByIdDesc(userId, before, limit)
            : messageRepository.findByUserIdOrderByIdDesc(userId, limit);
    }

    private List<ActiveTask> findActiveTasks(Long userId) {
        List<Task> tasks = taskRepository.findActive(userId);
        if (tasks.isEmpty()) {
            return List.of();
        }
        Map<Long, Integer> planVersions = findPlanVersions(tasks);
        return tasks.stream()
            .map(task -> new ActiveTask(
                task.getId(), task.getStatus(), planVersions.get(task.getId()), task.getPendingMessageId(),
                task.getExpiresAt(), task.isReconciliationRequired()))
            .toList();
    }

    // 작업마다 아직 유효한 제안의 버전
    private Map<Long, Integer> findPlanVersions(List<Task> tasks) {
        Map<Long, Integer> planVersions = new HashMap<>();
        plannedActionRepository.findCurrent(tasks.stream().map(Task::getId).toList())
            .forEach(plan -> planVersions.put(plan.getTaskId(), plan.getPlanVersion()));
        return planVersions;
    }

    private Message toMessage(TaskMessage message) {
        return new Message(
            message.getId(), message.getTaskId(), message.getRole(), message.getType(), message.getContent(),
            message.publicPayload(), message.getCreatedAt());
    }
}
