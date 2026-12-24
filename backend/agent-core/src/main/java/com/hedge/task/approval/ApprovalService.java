package com.hedge.task.approval;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.task.approval.ApprovalPlans.StoredPlan;
import com.hedge.task.approval.ApprovalTasks.LockedTask;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class ApprovalService {

    private final ApprovalPorts ports;

    /**
     * 사용자가 본 제안을 승인하고 워커의 실행을 큐에 등록. 제안, 작업, 큐는 모두 바뀌거나 모두 그대로임.
     * 이미 승인한 제안을 다시 승인하면 INVALID_STATE. 같은 Idempotency-Key에 처음 응답을 돌려주는 것은 HEDGEV2-22에서 추가.
     *
     * <p>작업을 잠근 뒤에 제안을 읽으므로 기다리는 동안 저장된 새 제안과 취소까지 보임. READ_COMMITTED는 명령 전달, 허용
     * 해제와 같게 맞춘 것으로, 잠그기 전에 일반 조회가 추가돼도 그 시점의 값에 묶이지 않게 함.
     *
     * @param userId      로그인한 사용자. 요청 본문의 값을 넘기면 안 됨
     * @param planVersion 사용자가 화면에서 본 제안의 버전
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void approve(long userId, long deviceId, long taskId, int planVersion) {
        if (!ports.tasks().lockDevice(userId, deviceId)) {
            throw new BusinessException(ApprovalErrorCode.DEVICE_NOT_REGISTERED);
        }
        // 작업이 이미 다른 폰에 정해졌으면 바꾸지 않음. 명령 결과 API와 같이 404
        LockedTask task = ports.tasks().lock(taskId)
            .filter(found -> found.userId() == userId)
            .filter(found -> found.deviceId() == null || found.deviceId() == deviceId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        StoredPlan plan = ports.plans().findLatest(taskId).orElseThrow(() -> invalidState(task));
        if (plan.planVersion() != planVersion) {
            throw new BusinessException(
                ApprovalErrorCode.PLAN_OUTDATED, Map.of("currentPlanVersion", plan.planVersion()));
        }
        Instant now = Instant.now();
        if (!task.is("AWAITING_APPROVAL") || task.reconciliationRequired() || isExpired(task, now)
            || !plan.status().equals("PENDING")) {
            throw invalidState(task);
        }
        if (!plan.isIntact()) {
            throw new IllegalStateException("Plan differs from its card: " + plan.planId());
        }
        // 철회한 뒤 다시 허용했어도 ID가 같으므로, 철회할 때 제안을 취소하는 것은 철회하는 쪽의 책임
        ports.sites().findAllowedId(userId, plan.card().siteOrigin())
            .filter(id -> id == plan.sitePermissionId())
            .orElseThrow(() -> invalidState(task));
        if (!ports.plans().approve(plan.planId(), now)) {
            throw new IllegalStateException("Plan changed without the task lock: " + plan.planId());
        }
        ports.tasks().approve(taskId, deviceId);
    }

    private static boolean isExpired(LockedTask task, Instant now) {
        return task.is("EXPIRED")
            || (task.is("AWAITING_APPROVAL") && (task.expiresAt() == null || !now.isBefore(task.expiresAt())));
    }

    private static BusinessException invalidState(LockedTask task) {
        Map<String, Object> details = new HashMap<>(Map.of("currentStatus", task.status()));
        if (task.reconciliationRequired()) {
            details.put("reason", "RECONCILING");
        } else if (isExpired(task, Instant.now())) {
            details.put("reason", "EXPIRED");
        }
        return new BusinessException(ApprovalErrorCode.INVALID_STATE, details);
    }
}
