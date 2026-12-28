package com.hedge.task;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

// 질문, 사이트 허용, 직접 하기 카드에 답함. 승인 카드는 ApprovalService에서 처리
@Service
@RequiredArgsConstructor
public class CardAnswerService {

    private final TaskRepository taskRepository;
    private final TaskStateService taskStateService;
    private final MessageWriter messageWriter;
    private final SitePermissionAnswers sitePermissionAnswers;

    /**
     * 답, 작업의 폰과 상태, 큐 등록은 모두 저장되거나 모두 취소됨. 같은 Idempotency-Key에 처음 응답을 돌려주는 것은
     * HEDGEV2-22에서 추가.
     *
     * <p>이전에 받은 승인과 반영 여부 확인(reconciliationRequired)은 그대로 둠. PLANNING에서는 이전 승인으로 쓸 수 없고,
     * 사용자의 답만으로 사이트에 반영됐는지 정하지 않음.
     *
     * @param userId    로그인한 사용자. 요청 본문의 값을 넘기면 안 됨
     * @param messageId 답하는 카드
     * @param optionId  고른 선택지. text와 둘 중 하나만 있어야 함
     * @param text      직접 적은 답. 질문 카드에서만 사용
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public TaskRef answer(long userId, long deviceId, long taskId, long messageId, String optionId, String text) {
        if ((optionId == null) == (text == null)) {
            throw new BusinessException(CommonErrorCode.INVALID_INPUT);
        }
        taskRepository.lockDeviceForUpdate(userId, deviceId)
            .orElseThrow(() -> new BusinessException(TaskErrorCode.DEVICE_NOT_REGISTERED));
        // 작업이 이미 다른 폰에 정해졌으면 바꾸지 않음. 승인과 같이 404
        Task task = taskRepository.findByIdForUpdate(taskId)
            .filter(found -> found.getUserId() == userId)
            .filter(found -> found.getDeviceId() == null || found.getDeviceId() == deviceId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        Card card = taskStateService.findPendingCard(taskId, messageId).orElseThrow(() ->
            task.getStatus() == TaskStatus.AWAITING_INPUT
                ? new BusinessException(TaskErrorCode.QUESTION_OUTDATED) : invalidState(task));
        String reply = toReply(card, optionId, text);

        task.assignDevice(deviceId);
        taskRepository.flush(); // 사이트 허용의 구현이 SQL로 작업을 읽어도 정한 폰이 보이게 함
        if (card.type() == MessageType.SITE_PERMISSION) {
            requireAccepted(task, sitePermissionAnswers.answer(userId, deviceId, taskId, messageId, optionId));
        } else {
            requireAccepted(task, taskStateService.answer(taskId, messageId));
            messageWriter.write(
                task, MessageRole.USER, MessageType.TEXT, reply, new CardReply(messageId, optionId).toPayload());
        }
        return task.toRef();
    }

    // 대화에 남길 글. 고른 선택지는 앱이 보낸 글이 아니라 저장된 카드에서 꺼냄
    private static String toReply(Card card, String optionId, String text) {
        if (text != null && card.type() == MessageType.QUESTION) {
            return text;
        }
        return card.findOptionLabel(optionId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.INVALID_INPUT));
    }

    // 지금 기다리는 카드인 것은 이미 확인했으므로 남은 이유는 기한이 지난 것뿐
    private static void requireAccepted(Task task, EventOutcome outcome) {
        if (outcome == EventOutcome.NOT_ALLOWED) {
            throw invalidState(task);
        }
        if (outcome != EventOutcome.ACCEPTED) {
            throw new IllegalStateException("Task changed without the task lock: " + task.getId());
        }
    }

    private static BusinessException invalidState(Task task) {
        Map<String, Object> details = new HashMap<>(Map.of("currentStatus", task.getStatus()));
        if (task.getStatus() == TaskStatus.EXPIRED || task.getStatus() == TaskStatus.AWAITING_INPUT) {
            details.put("reason", "EXPIRED");
        }
        return new BusinessException(TaskErrorCode.INVALID_STATE, details);
    }
}
