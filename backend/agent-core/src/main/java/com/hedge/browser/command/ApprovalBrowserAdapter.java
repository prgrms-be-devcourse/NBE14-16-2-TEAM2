package com.hedge.browser.command;

import com.hedge.browser.permission.SitePermissionService;
import com.hedge.task.approval.ApprovalBrowser;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 승인 서비스가 화면과 쓰기의 결과를 확인하는 통로
@Component
@RequiredArgsConstructor
class ApprovalBrowserAdapter implements ApprovalBrowser {

    private final BrowserCommandRepository commandRepository;
    private final ApprovedPlanReader approvedPlanReader;
    private final SitePermissionService sitePermissionService;

    // 가장 최근 화면을 믿을 수 없으면 그 앞의 화면으로 대신하지 않음. 명령은 작업에 정해진 폰에만 전달되고 그 폰은 바뀌지 않음
    @Override
    public Optional<Screen> findLatestScreen(long taskId, long deviceId) {
        return commandRepository.findFirstByTaskIdAndStatusOrderByCommandNoDesc(taskId, CommandStatus.DONE)
            .flatMap(command -> command.findScreen().map(result -> toScreen(command.getId(), result)));
    }

    @Override
    public boolean mayHaveSubmitted(long taskId) {
        return commandRepository.findByTaskIdOrderByCommandNo(taskId).stream()
            .anyMatch(BrowserCommand::mayHaveSubmitted);
    }

    @Override
    public Outcome findOutcome(long planId) {
        List<BrowserCommand> unsettled = commandRepository.findByPlannedActionId(planId).stream()
            .filter(BrowserCommand::mayHaveSubmitted).toList();
        if (unsettled.isEmpty()) {
            return Outcome.NOT_APPLIED;
        }
        BrowserCommand submit = unsettled.getLast();
        if (unsettled.size() > 1 || submit.getType() != CommandType.CLICK) {
            return Outcome.UNKNOWN;
        }
        return isConfirmed(submit) ? Outcome.APPLIED : Outcome.UNKNOWN;
    }

    // 제출 명령이 제때 성공해 연 화면과, 그 뒤 마지막으로 다시 읽은 화면을 모두 확인. 결과 불명이나 늦은 결과면 연 화면이 없음
    private boolean isConfirmed(BrowserCommand submit) {
        String siteOrigin = submit.getPayload().siteOrigin();
        if (!sitePermissionService.isPracticeSite(siteOrigin)) {
            return false;
        }
        Optional<CommandResult> opened = submit.findScreen();
        Optional<CommandResult> reread = commandRepository.findByTaskIdOrderByCommandNo(submit.getTaskId()).stream()
            .filter(command -> command.getCommandNo() > submit.getCommandNo()
                && command.getType() == CommandType.READ && command.getStatus() == CommandStatus.DONE)
            .reduce((first, last) -> last)
            .flatMap(BrowserCommand::findScreen);
        return opened.isPresent() && reread.isPresent()
            && approvedPlanReader.findApproved(submit.getTaskId(), submit.getPayload().planVersion())
                .filter(plan -> AppliedEvidence.confirms(siteOrigin, plan, opened.get(), reread.get())).isPresent();
    }

    private static Screen toScreen(long commandId, CommandResult result) {
        return new Screen(
            commandId, result.screen().url(), result.screen().truncated(), result.screen().hasPasswordField(),
            result.submissionTargets().stream().map(found -> new Target(
                found.elementNo(), found.target().actionUrl(), found.target().method(),
                found.target().contextLabel())).toList(),
            result.items().stream()
                .map(item -> new Item(item.elementNo(), item.kind().text(), item.label())).toList());
    }
}
