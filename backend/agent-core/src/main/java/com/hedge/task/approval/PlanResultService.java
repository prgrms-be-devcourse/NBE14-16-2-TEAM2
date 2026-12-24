package com.hedge.task.approval;

import com.hedge.agent.tool.AskCall;
import com.hedge.task.approval.ApprovalBrowser.Outcome;
import com.hedge.task.approval.ApprovalTasks.LockedTask;
import com.hedge.task.approval.ApprovedPlanService.ApprovedPlan;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 승인한 쓰기의 결과 카드. 사이트에서 확인한 결과와 모델의 말이 같을 때만 성공이나 실패로 끝냄
@Service
@RequiredArgsConstructor
public class PlanResultService {

    private static final String UNKNOWN_TEXT = "사이트에 반영됐는지 확인하지 못했어요. 사이트에서 직접 확인해 주세요.";

    private final ApprovalPorts ports;
    private final ApprovedPlanService approvedPlans;

    public enum Report {
        FINISHED, // RESULT 카드를 남기고 작업을 끝냄
        UNKNOWN, // 결과를 몰라 TEXT를 남기고 확인이 필요한 작업으로 표시. 다시 쓰지 않음
        IGNORED // 이미 끝났거나 실행 중이 아닌 작업. 아무것도 바꾸지 않음
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Report report(long taskId, long expectedVersion, AskCall result) {
        if (result.type() != AskCall.Type.RESULT) {
            throw new IllegalArgumentException("RESULT가 아닙니다: " + result.type());
        }
        LockedTask task = ports.tasks().lock(taskId).orElse(null);
        if (task == null || !task.is("EXECUTING") || task.version() != expectedVersion) {
            return Report.IGNORED;
        }
        ApprovedPlan plan = approvedPlans.findLatestApproved(taskId).orElse(null);
        Outcome outcome = plan == null ? Outcome.UNKNOWN : ports.browser().findOutcome(plan.planId());
        if (outcome != (result.status() == AskCall.Status.DONE ? Outcome.APPLIED : Outcome.NOT_APPLIED)) {
            ports.tasks().holdForReconciliation(taskId, UNKNOWN_TEXT);
            return Report.UNKNOWN;
        }
        ResultCard card = new ResultCard(
            plan.planVersion(), plan.snapshot().siteOrigin(), plan.snapshot().targetUrl(), result.status(),
            result.title(), plan.fields());
        if (!ports.plans().finish(plan.planId(), card, Instant.now())) {
            throw new IllegalStateException("Plan changed without the task lock: " + plan.planId());
        }
        ports.tasks().finish(taskId, result.content(), card);
        return Report.FINISHED;
    }
}
