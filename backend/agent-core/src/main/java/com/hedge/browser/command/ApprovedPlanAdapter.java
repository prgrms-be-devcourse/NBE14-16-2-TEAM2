package com.hedge.browser.command;

import com.hedge.task.approval.ApprovedPlanService;
import com.hedge.task.approval.PlanSnapshot;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class ApprovedPlanAdapter implements ApprovedPlanReader {

    private final ApprovedPlanService approvedPlanService;

    @Override
    public Optional<ApprovedPlan> findApproved(long taskId, int planVersion) {
        return approvedPlanService.findApproved(taskId, planVersion).map(plan -> new ApprovedPlan(
            plan.fields(), targetOf(plan.snapshot()), plan.snapshot().screenCommandId(), plan.snapshot().submitNo()));
    }

    static SubmissionTarget targetOf(PlanSnapshot snapshot) {
        return new SubmissionTarget(snapshot.actionUrl(), snapshot.method(), snapshot.contextLabel());
    }
}
