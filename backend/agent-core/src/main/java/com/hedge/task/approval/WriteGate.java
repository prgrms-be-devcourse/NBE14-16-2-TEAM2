package com.hedge.task.approval;

import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.task.approval.ApprovalBrowser.Screen;
import com.hedge.task.approval.ApprovalTasks.LockedTask;
import com.hedge.task.approval.ApprovedPlanService.ApprovedPlan;
import com.hedge.task.approval.WriteDecision.Denied;
import com.hedge.task.approval.WriteDecision.Read;
import com.hedge.task.approval.WriteDecision.Write;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 모델이 고른 조작이 쓰기인지 정하고, 쓰기면 승인한 내용과 같은지 확인. 명령을 만들기 전에 호출.
 * 모델이 쓰기인지 말하거나 값을 보낼 방법은 없음.
 */
@Service
@RequiredArgsConstructor
public class WriteGate {

    private final ApprovalPorts ports;
    private final ApprovedPlanService approvedPlans;

    @Transactional(propagation = Propagation.MANDATORY)
    public WriteDecision authorize(long taskId, ActCall call) {
        LockedTask task = ports.tasks().lock(taskId).orElse(null);
        if (task == null) {
            return new Denied(ToolErrorCode.NOT_APPROVED);
        }
        Optional<Screen> screen = Optional.ofNullable(task.deviceId())
            .flatMap(deviceId -> ports.browser().findLatestScreen(taskId, deviceId));
        return switch (call.type()) {
            case SCROLL -> new Read();
            case OPEN -> maySubmit(taskId, call.url(), screen) ? new Denied(ToolErrorCode.NOT_APPROVED) : new Read();
            // 이동만 하는 것이 분명한 링크가 아니면 모두 쓰기
            case CLICK -> screen.filter(found -> found.isLink(call.elementNo())).isPresent()
                ? new Read() : authorizeWrite(task, call, screen);
            case INPUT -> authorizeWrite(task, call, screen);
        };
    }

    // GET 폼은 주소에 값을 붙여 여는 것만으로 제출됨. 모델이 고른 값이 붙은 주소는 폼을 본 적이 없어도 이동인지 알 수 없어
    // 쓰기로 봄(계약 02). 사용자가 직접 적은 주소는 열되, 그런 폼이 있을 수 있는 화면에서는 막음
    private boolean maySubmit(long taskId, String url, Optional<Screen> screen) {
        return url.contains("?")
            && (screen.filter(Screen::mayHaveGetForm).isPresent() || !isWrittenByUser(taskId, url));
    }

    // 주소의 일부만 옮긴 것이나 다른 주소 안에 들어 있는 것은 제외. 바로 뒤에 한글이 붙으면 값인지 조사인지 알 수 없어 제외
    private boolean isWrittenByUser(long taskId, String url) {
        Pattern whole = Pattern.compile(
            "(?<![!-~&&[^(\"'<]])" + Pattern.quote(url) + "(?=[,.)\"'>]?(?:\\s|$))");
        return ports.tasks().findUserTexts(taskId).stream().anyMatch(text -> whole.matcher(text).find());
    }

    private WriteDecision authorizeWrite(LockedTask task, ActCall call, Optional<Screen> latest) {
        ApprovedPlan plan = task.is("APPROVED") || task.is("EXECUTING")
            ? approvedPlans.findLatestApproved(task.taskId()).orElse(null) : null;
        if (plan == null) {
            return new Denied(ToolErrorCode.NOT_APPROVED);
        }
        if (!approvedPlans.isSiteAllowed(task, plan)) {
            return new Denied(ToolErrorCode.SITE_NOT_ALLOWED);
        }
        if (task.reconciliationRequired() || ports.browser().mayHaveSubmitted(task.taskId())) {
            return new Denied(ToolErrorCode.RESULT_UNKNOWN);
        }
        Screen screen = latest.filter(found -> isApprovedForm(found, plan)).orElse(null);
        if (screen == null) {
            return new Denied(ToolErrorCode.SCREEN_CHANGED);
        }
        return call.type() == ActCall.Type.INPUT ? input(call, screen, plan) : submit(call, screen, plan);
    }

    // 승인할 때와 주소, 제출 대상, 칸의 구성이 모두 같은 화면인지. 번호와 값은 바뀔 수 있음
    private boolean isApprovedForm(Screen screen, ApprovedPlan plan) {
        return !screen.truncated() && !screen.hasPasswordField()
            && plan.snapshot().targetUrl().equals(screen.url())
            && screen.targets().stream().anyMatch(plan.snapshot()::hasSameTarget)
            && plan.snapshot().form().equals(PlanSnapshot.formOf(screen))
            && PlanProposalService.hasEveryField(screen, plan.fields());
    }

    private WriteDecision input(ActCall call, Screen screen, ApprovedPlan plan) {
        Set<String> approved = plan.fields().stream().map(field -> field.label()).collect(Collectors.toSet());
        if (!call.inputs().stream().allMatch(input -> approved.contains(input.field()))) {
            return new Denied(ToolErrorCode.NOT_APPROVED);
        }
        if (!call.inputs().stream().allMatch(input -> input.elementNo().equals(numberOf(screen, input.field())))) {
            return new Denied(ToolErrorCode.ELEMENT_NOT_FOUND);
        }
        return write(plan, screen, null, call.inputs());
    }

    private WriteDecision submit(ActCall call, Screen screen, ApprovedPlan plan) {
        if (screen.findTarget(call.elementNo()).filter(plan.snapshot()::hasSameTarget).isEmpty()) {
            return new Denied(ToolErrorCode.NOT_APPROVED);
        }
        return write(plan, screen, call.elementNo(), plan.fields().stream()
            .map(field -> new ActCall.Input(numberOf(screen, field.label()), field.label())).toList());
    }

    private Integer numberOf(Screen screen, String label) {
        return screen.findField(label).orElseThrow().elementNo();
    }

    private Write write(ApprovedPlan plan, Screen screen, Integer submitNo, List<ActCall.Input> inputs) {
        return new Write(plan.planId(), plan.planVersion(), plan.snapshot(), screen.commandId(), submitNo, inputs);
    }
}
