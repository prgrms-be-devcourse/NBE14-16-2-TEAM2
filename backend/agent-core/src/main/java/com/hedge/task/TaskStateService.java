package com.hedge.task;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 워커 밖에서 온 사건으로 작업의 상태를 바꾸는 공통 서비스. 브라우저 결과, 사용자의 답, 취소, 권한 철회에서 사용.
 *
 * <p>모든 메서드는 호출한 쪽의 트랜잭션 안에서만 실행됨. 결과나 답의 저장, 상태 변경, 큐 등록이 함께 커밋되게 하기 위함.
 * 바꾼 내용은 바로 DB에 보내므로 같은 트랜잭션의 SQL로도 보임.
 *
 * <p>잠금 순서는 devices → tasks → 그 밖의 행 → users. 한 트랜잭션에서 작업 여러 개를 바꾸면 모두 ID 순서로 먼저
 * {@link #lock}한 뒤 바꿈.
 */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class TaskStateService {

    private static final Set<TaskStatus> ENDS = EnumSet.of(TaskStatus.CANCELED, TaskStatus.FAILED, TaskStatus.EXPIRED);

    private final TaskRepository taskRepository;
    private final TaskMessageRepository messageRepository;
    private final PlannedActionRepository plannedActionRepository;
    private final MessageWriter messageWriter;
    private final TaskQueue taskQueue;
    private final TaskScreens taskScreens;

    // 상태를 확인한 뒤 함께 저장할 내용이 있을 때 먼저 호출. 없는 작업이면 빈 값
    public Optional<TaskRef> lock(long taskId) {
        return taskRepository.findByIdForUpdate(taskId).map(Task::toRef);
    }

    /**
     * 이 사용자의 끝나지 않은 작업과 반영 여부를 확인할 작업을 모두 ID 순서로 잠금. 사이트 허용 해제처럼 여러 작업을 함께
     * 바꾸기 전에, 다른 행을 잠그지 않은 상태에서 호출. 기다리는 동안 끝난 작업은 결과에서 빠짐.
     *
     * <p>한 번에 잠그는 쿼리는 인덱스를 읽은 순서로 잠가 다른 요청과 교착될 수 있어 번호를 읽고 하나씩 잠금.
     *
     * <p>호출한 뒤에 생긴 작업은 잠기지 않음. 막으려고 users를 먼저 잠그면 tasks → users 순서와 어긋남. 새 작업은 아직
     * 제안이나 명령이 없고, 만들 때 권한 행을 잠그고 다시 확인하므로 해제한 사이트에 쓸 수 없음.
     */
    public List<TaskRef> lockActive(long userId) {
        return taskRepository.findUnsettledIds(userId).stream()
            .map(id -> taskRepository.findByIdForUpdate(id).map(Task::toRef))
            .flatMap(Optional::stream)
            .filter(task -> !task.status().isTerminal() || task.reconciliationRequired())
            .toList();
    }

    // 이미 다른 행을 잠가 작업을 기다릴 수 없을 때. 다른 요청이 잠갔으면 false
    public boolean tryLock(long taskId) {
        return taskRepository.lockIfFree(taskId).isPresent();
    }

    /**
     * 잠그지 못한 작업의 제안을 취소하고 루프를 다시 실행하게 함. 상태는 루프가 다음 실행에서 정함. 그 사이 작업이 바뀌면
     * 등록한 실행은 버려지고, 작업을 잠근 쪽이 바뀐 권한을 보고 이어 감.
     */
    public void cancelPlansAndRunAgain(long taskId) {
        plannedActionRepository.cancel(taskId, EnumSet.of(PlanStatus.PENDING, PlanStatus.APPROVED));
        taskRepository.findVersion(taskId).ifPresent(version -> taskQueue.enqueue(new TaskRun(taskId, version)));
    }

    /**
     * 폰의 결과가 와서 루프를 다시 실행. PLANNING과 EXECUTING에서만 가능하고 상태는 그대로임. 같은 결과로 두 번 부르지
     * 않는 것은 호출한 쪽의 책임이며, 결과를 저장한 행을 잠그고 처음 저장할 때만 호출하면 됨.
     *
     * <p>카드의 답은 {@link #answer}를 사용. 승인(HEDGEV2-19)과 이어서 하기(HEDGEV2-40)는 다시 확인할 것이 있어
     * NOT_ALLOWED.
     */
    public EventOutcome resume(long taskId) {
        return resume(find(taskId));
    }

    // 결과를 기다리기 시작한 때의 version을 알고 있을 때. 같은 version으로는 한 번만 반영됨
    public EventOutcome resume(long taskId, long expectedVersion) {
        Task task = find(taskId);
        return isStale(task, expectedVersion) ? EventOutcome.STALE : resume(task);
    }

    // 사용자가 카드에 답해서 루프를 다시 실행. 지금 기다리는 카드가 아니면 STALE, 답할 기한이 지났으면 NOT_ALLOWED
    public EventOutcome answer(long taskId, long messageId) {
        Task task = find(taskId);
        if (task.getStatus().isTerminal()) {
            return EventOutcome.ENDED;
        }
        if (task.getStatus() != TaskStatus.AWAITING_INPUT || !Long.valueOf(messageId).equals(task.getPendingMessageId())) {
            return EventOutcome.STALE;
        }
        if (!Instant.now().isBefore(task.getExpiresAt())) {
            return EventOutcome.NOT_ALLOWED;
        }
        return runAgain(task, TaskStatus.PLANNING);
    }

    // 지금 답을 기다리는 카드. 승인 카드는 planVersion으로 찾으므로 여기에 없음. 지난 카드의 번호면 빈 값
    public Optional<Card> findPendingCard(long taskId, long messageId) {
        return taskRepository.findByIdForUpdate(taskId)
            .filter(task -> task.getStatus() == TaskStatus.AWAITING_INPUT
                && Long.valueOf(messageId).equals(task.getPendingMessageId()))
            .flatMap(task -> messageRepository.findById(messageId))
            .map(message -> new Card(message.getType(), message.getContent(), message.getPayload()));
    }

    // 카드에 고른 답을 대화에 남김. 상태는 answer로 바꿈. users를 잠그므로 다른 행을 모두 잠근 뒤에 호출
    public void writeUserText(long taskId, String text) {
        messageWriter.write(find(taskId), MessageRole.USER, MessageType.TEXT, text, null);
    }

    // 서버의 안내를 대화에 남김. writeUserText와 같이 다른 행을 모두 잠근 뒤에 호출
    public void writeAgentText(long taskId, String text) {
        messageWriter.writeAgentText(find(taskId), text);
    }

    // 보낸 쓰기의 반영 여부를 모름. 상태는 그대로 두고, 사이트에서 확인하기 전에는 새로 쓰지 못하게 함
    public void requireReconciliation(long taskId) {
        find(taskId).requireReconciliation();
        taskRepository.flush();
    }

    // 카드를 저장하고 답을 기다림. PLANNING이나 EXECUTING에서만 가능
    public EventOutcome askUser(long taskId, long expectedVersion, Card card) {
        Task task = find(taskId);
        if (task.getStatus().isTerminal()) {
            return EventOutcome.ENDED;
        }
        if (isStale(task, expectedVersion)) {
            return EventOutcome.STALE;
        }
        if (!task.getStatus().canMoveTo(TaskStatus.AWAITING_INPUT)) {
            return EventOutcome.NOT_ALLOWED;
        }
        messageWriter.showCard(task, card);
        taskRepository.flush();
        return EventOutcome.ACCEPTED;
    }

    /**
     * 취소, 실패, 만료로 작업을 끝내고 유효한 제안을 취소하고 저장한 화면을 지움. 실행 중인 루프의 결과와 큐에 남은 실행은 모두 버려짐.
     * 폰에 보낼 명령의 취소는 호출한 쪽에서 같은 트랜잭션으로 처리.
     *
     * @param notice         대화에 남길 안내. 남기지 않으면 null
     * @param outcomeUnknown 이미 전달한 쓰기가 사이트에 반영됐는지 모르면 true. 승인된 제안을 취소로 단정하지 않고
     *                       반영 여부를 확인할 작업으로 표시함
     */
    public EventOutcome finish(long taskId, TaskStatus end, String failReason, String notice, boolean outcomeUnknown) {
        if (!ENDS.contains(end)) {
            throw new IllegalArgumentException("이 메서드로 끝낼 수 없는 상태입니다: " + end);
        }
        Task task = find(taskId);
        if (task.getStatus().isTerminal()) {
            return EventOutcome.ENDED;
        }
        if (!task.getStatus().canMoveTo(end)) {
            return EventOutcome.NOT_ALLOWED;
        }
        task.end(end, failReason);
        if (outcomeUnknown) {
            task.requireReconciliation();
        }
        plannedActionRepository.cancel(
            taskId, outcomeUnknown ? EnumSet.of(PlanStatus.PENDING) : EnumSet.of(PlanStatus.PENDING, PlanStatus.APPROVED));
        taskScreens.clear(taskId);
        if (notice != null) {
            messageWriter.writeAgentText(task, notice);
        }
        taskRepository.flush();
        return EventOutcome.ACCEPTED;
    }

    private EventOutcome resume(Task task) {
        TaskStatus status = task.getStatus();
        if (status.isTerminal()) {
            return EventOutcome.ENDED;
        }
        if (status != TaskStatus.PLANNING && status != TaskStatus.EXECUTING) {
            return EventOutcome.NOT_ALLOWED;
        }
        return runAgain(task, status);
    }

    private EventOutcome runAgain(Task task, TaskStatus next) {
        task.moveTo(next);
        taskRepository.flush();
        taskQueue.enqueue(new TaskRun(task.getId(), task.getVersion()));
        return EventOutcome.ACCEPTED;
    }

    // 끝난 작업은 version과 상관없이 ENDED로 알림
    private boolean isStale(Task task, long expectedVersion) {
        return !task.getStatus().isTerminal() && task.getVersion() != expectedVersion;
    }

    private Task find(long taskId) {
        return taskRepository.findByIdForUpdate(taskId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
    }
}
