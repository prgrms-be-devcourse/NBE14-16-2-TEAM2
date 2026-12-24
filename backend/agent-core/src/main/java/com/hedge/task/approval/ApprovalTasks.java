package com.hedge.task.approval;

import com.hedge.agent.tool.AskCall;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 작업 상태, 메시지, 큐를 바꾸는 통로. 구현은 com.hedge.task의 ApprovalTaskAdapter. 모두 호출한 쪽의 트랜잭션에서 실행돼야 하고, 새 트랜잭션을 열거나
 * 커밋한 뒤에 큐를 등록하면 안 됨. 상태를 바꿀 수 없으면 예외를 던져 전체를 취소.
 */
public interface ApprovalTasks {

    // 이 사용자의 기기인지 확인하고 커밋할 때까지 지워지지 않게 잠금. 작업보다 먼저 호출됨
    boolean lockDevice(long userId, long deviceId);

    // FOR UPDATE. 잠금을 기다리는 동안 바뀐 값까지 읽어야 함
    Optional<LockedTask> lock(long taskId);

    // 이 작업에서 사용자가 쓴 글. 모델이나 페이지의 글을 넣으면 안 됨
    List<String> findUserTexts(long taskId);

    // PLAN 카드를 저장하고 PLANNING → AWAITING_APPROVAL. card.snapshot은 서버 내부용이라 앱에 보내면 안 됨
    void awaitApproval(long taskId, String content, PlanCard card, Instant expiresAt);

    // 사용자가 직접 하도록 HANDOFF 카드를 저장하고 PLANNING → AWAITING_INPUT
    void handOff(long taskId, String content, AskCall.HandoffReason reason, String siteOrigin);

    // AWAITING_APPROVAL → APPROVED. 기다리던 카드와 기한을 지우고, 정해진 폰이 없으면 이 폰으로 정하고, 큐에 한 번 등록
    void approve(long taskId, long deviceId);

    // APPROVED → EXECUTING. 워커가 진행권을 얻을 때이므로 version은 그대로 두어야 재시작한 워커가 이어서 처리할 수 있음
    void startExecution(long taskId);

    // RESULT 카드를 저장하고 status가 DONE이면 COMPLETED, FAILED면 FAILED. 결과를 확인했으므로 reconciliationRequired도 끔
    void finish(long taskId, String content, ResultCard card);

    // 상태는 그대로 두고 reconciliationRequired를 켠 뒤 TEXT를 남김
    void holdForReconciliation(long taskId, String text);

    /**
     * @param deviceId  작업에 정해진 폰. 아직 없으면 null
     * @param status    tasks.status
     * @param expiresAt 답을 기다리는 기한. 기다리는 상태가 아니면 null
     */
    record LockedTask(
        long taskId, long userId, Long deviceId, String status, long version, Instant expiresAt,
        boolean reconciliationRequired
    ) {

        boolean is(String expected) {
            return status.equals(expected);
        }
    }
}
