package com.hedge.task.approval;

import com.hedge.agent.tool.AskCall;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

// planned_actions 저장소. 구현은 com.hedge.task의 ApprovalPlanAdapter. 작업 행을 잠근 트랜잭션에서만 호출됨
public interface ApprovalPlans {

    // 버전이 가장 큰 제안. 상태와 상관없이 돌려줌
    Optional<StoredPlan> findLatest(long taskId);

    // PENDING으로 저장. reason은 없으면 null
    void save(long taskId, int planVersion, PlanSnapshot snapshot, String title, List<AskCall.Field> fields, String reason);

    // PENDING과 APPROVED를 SUPERSEDED로 변경
    void supersede(long taskId);

    // PENDING일 때만 APPROVED로 바꾸고 approved_at을 기록. 바꾸지 못했으면 false
    boolean approve(long planId, Instant approvedAt);

    // APPROVED일 때만 result.status의 DONE이나 FAILED로 바꾸고 result와 executed_at을 기록. 바꾸지 못했으면 false
    boolean finish(long planId, ResultCard result, Instant executedAt);

    /**
     * @param status planned_actions.status
     * @param card   같은 버전의 PLAN 메시지에 저장한 내용. 없으면 null
     */
    record StoredPlan(
        long planId, int planVersion, String status, Instant approvedAt, long sitePermissionId, String targetUrl,
        String title, List<AskCall.Field> fields, String reason, PlanCard card
    ) {

        boolean isApproved() {
            return status.equals("APPROVED") && approvedAt != null && isIntact();
        }

        // 사용자가 카드에서 본 내용과 실행에 쓸 내용이 같은지
        boolean isIntact() {
            return card != null && card.snapshot() != null
                && card.equals(PlanCard.of(planVersion, card.snapshot(), title, fields, reason))
                && targetUrl.equals(card.snapshot().targetUrl())
                && sitePermissionId == card.snapshot().sitePermissionId();
        }
    }
}
