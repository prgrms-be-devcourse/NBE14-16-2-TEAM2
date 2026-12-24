package com.hedge.task.approval;

import com.hedge.agent.tool.AskCall;
import com.hedge.task.approval.ApprovalPlans.StoredPlan;
import com.hedge.task.approval.ApprovalTasks.LockedTask;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 승인된 제안을 읽는 유일한 통로. 사이트에 쓸 값은 여기서 꺼낸 것만 사용
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ApprovedPlanService {

    private final ApprovalPorts ports;

    /**
     * @param fields   승인한 값 전부. 로그에 남기지 않음
     * @param snapshot 승인한 제출 대상
     */
    public record ApprovedPlan(long planId, int planVersion, List<AskCall.Field> fields, PlanSnapshot snapshot) {
    }

    // 명령을 만들거나 전달할 때 사용. 작업 행을 잠근 상태에서 호출. 승인된 최신 제안이 아니면 빈 값
    public Optional<ApprovedPlan> findApproved(long taskId, int planVersion) {
        return findLatestApproved(taskId).filter(plan -> plan.planVersion() == planVersion);
    }

    Optional<ApprovedPlan> findLatestApproved(long taskId) {
        return ports.plans().findLatest(taskId).filter(StoredPlan::isApproved)
            .map(plan -> new ApprovedPlan(plan.planId(), plan.planVersion(), plan.fields(), plan.card().snapshot()));
    }

    // 승인한 작업의 큐를 워커가 처리하기 시작할 때 호출. 승인과 권한이 아직 유효할 때만 EXECUTING으로 바꾸고 true
    public boolean startExecution(long taskId, long expectedVersion) {
        boolean valid = ports.tasks().lock(taskId)
            .filter(task -> task.is("APPROVED") && task.version() == expectedVersion && !task.reconciliationRequired())
            .filter(task -> findLatestApproved(taskId).filter(plan -> isSiteAllowed(task, plan)).isPresent())
            .isPresent();
        if (valid) {
            ports.tasks().startExecution(taskId);
        }
        return valid;
    }

    boolean isSiteAllowed(LockedTask task, ApprovedPlan plan) {
        return ports.sites().findAllowedId(task.userId(), plan.snapshot().siteOrigin())
            .filter(id -> id == plan.snapshot().sitePermissionId()).isPresent();
    }
}
