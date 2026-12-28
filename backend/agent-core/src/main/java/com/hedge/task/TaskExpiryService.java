package com.hedge.task;

import com.hedge.task.approval.ApprovalBrowser;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

// 24시간 동안 답이 없는 질문과 제안을 끝냄. 앱을 기다리는 작업(AWAITING_APP)은 HEDGEV2-40, 41에서 처리
@Service
@RequiredArgsConstructor
public class TaskExpiryService {

    private static final int BATCH_SIZE = 100;
    private static final Set<TaskStatus> WAITING = EnumSet.of(TaskStatus.AWAITING_INPUT, TaskStatus.AWAITING_APPROVAL);
    private static final String NOTICE = "24시간 동안 답이 없어서 요청을 끝냈어요. 필요하면 다시 요청해 주세요.";
    private static final String UNKNOWN_NOTICE =
        "24시간 동안 답이 없어서 요청을 끝냈어요. 사이트에 반영됐는지 확인하지 못했어요. 사이트에서 직접 확인해 주세요.";

    private final TaskRepository taskRepository;
    private final TaskStateService taskStateService;
    private final MessageWriter messageWriter;
    private final ObjectProvider<ApprovalBrowser> approvalBrowser;

    // 기한이 지난 작업의 번호. 잠그지 않고 읽으므로 끝내기 전에 expire가 다시 확인함
    @Transactional(readOnly = true)
    public List<Long> findDue(Instant now) {
        return taskRepository.findDueIds(WAITING, now, Limit.of(BATCH_SIZE));
    }

    /**
     * 작업 하나를 끝냄. 잠금을 기다리는 동안 사용자가 답했거나 이미 끝났으면 아무것도 바꾸지 않고 false.
     *
     * <p>트랜잭션마다 작업을 하나만 잠그므로 다른 요청과 순서가 엇갈리지 않고, 하나가 실패해도 나머지는 그대로 끝남.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean expire(long taskId, Instant now) {
        Task task = taskRepository.findByIdForUpdate(taskId)
            .filter(found -> WAITING.contains(found.getStatus()))
            .filter(found -> found.getExpiresAt() != null && !now.isBefore(found.getExpiresAt()))
            .orElse(null);
        if (task == null) {
            return false;
        }
        ApprovalBrowser browser = approvalBrowser.getIfAvailable(); // 명령을 만드는 구현이 없으면 보낸 쓰기도 없음
        boolean outcomeUnknown = task.isReconciliationRequired() || browser != null && browser.mayHaveSubmitted(taskId);
        if (taskStateService.finish(taskId, TaskStatus.EXPIRED, null, null, outcomeUnknown) != EventOutcome.ACCEPTED) {
            throw new IllegalStateException("Task changed without the task lock: " + taskId);
        }
        taskRepository.cancelPendingCommands(taskId, now);
        messageWriter.writeAgentText(task, outcomeUnknown ? UNKNOWN_NOTICE : NOTICE); // users는 마지막에 잠금
        return true;
    }
}
