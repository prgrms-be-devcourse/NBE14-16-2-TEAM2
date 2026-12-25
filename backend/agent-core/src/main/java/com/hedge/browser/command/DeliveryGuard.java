package com.hedge.browser.command;

import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.AskCall;
import com.hedge.browser.command.ApprovedPlanReader.ApprovedPlan;
import com.hedge.browser.command.ClaimedCommand.ExpectedValue;
import com.hedge.browser.command.CommandResult.ItemKind;
import com.hedge.browser.command.CommandResult.ScreenItem;
import com.hedge.browser.command.CommandResult.ScreenTarget;
import com.hedge.browser.command.TaskRows.TaskRow;
import com.hedge.browser.permission.SiteOrigin;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

// 명령을 만들 때와 전달할 때마다 같은 기준으로 확인. 작업 행을 잠근 상태에서 호출. 확인할 수 없으면 전달하지 않음
@Component
@RequiredArgsConstructor
class DeliveryGuard {

    // 같은 승인으로 다시 골라도 되는 실패. 만료(COMMAND_EXPIRED)는 시작하지 않았어도 새로 승인받아야 함
    private static final Set<ResultErrorCode> NOT_STARTED =
        Set.of(ResultErrorCode.ELEMENT_NOT_FOUND, ResultErrorCode.PAGE_LOAD_FAILED);

    private final TaskRows taskRows;
    private final BrowserCommandRepository commandRepository;
    private final ObjectProvider<SitePermissionCheck> sitePermissionCheck;
    private final ObjectProvider<ApprovedPlanReader> approvedPlanReader;

    enum Verdict {
        DELIVER,
        HOLD, // 지금은 전달하지 않음. 그대로 두면 30초 뒤 만료
        OTHER_BUTTON, // 화면은 승인할 때와 같고 승인한 버튼도 있는데 다른 버튼을 고름. 전달은 HOLD와 같음
        NOT_APPROVED // 승인이 없거나 최신이 아님. 다시 유효해지지 않으므로 취소
    }

    // value와 expectedValues는 승인된 제안에서 꺼낸 값
    record Check(Verdict verdict, String value, List<ExpectedValue> expectedValues) {

        static final Check HOLD = new Check(Verdict.HOLD, null, null);
        static final Check OTHER_BUTTON = new Check(Verdict.OTHER_BUTTON, null, null);
        static final Check NOT_APPROVED = new Check(Verdict.NOT_APPROVED, null, null);
        static final Check READ = new Check(Verdict.DELIVER, null, null);
    }

    Check check(TaskRow task, BrowserCommand command) {
        CommandPayload payload = command.getPayload();
        if (!task.acceptsCommands() || !payload.isValidFor(command.getType(), command.isWrite())
            || !isSiteAllowed(task.userId(), payload.siteOrigin())) {
            return Check.HOLD;
        }
        return command.isWrite() ? checkWrite(task, command, payload) : checkRead(command);
    }

    boolean isSiteAllowed(long userId, String siteOrigin) {
        SitePermissionCheck permission = sitePermissionCheck.getIfAvailable();
        return permission != null && permission.isAllowed(userId, siteOrigin);
    }

    // 이동만 하는 것이 분명한 링크를 최근 화면에서 찾을 수 없으면 승인 없는 CLICK은 막음
    private Check checkRead(BrowserCommand command) {
        return command.getType() != CommandType.CLICK || findChosenScreen(command)
            .filter(screen -> isLink(screen, command.getPayload().elementNo())).isPresent() ? Check.READ : Check.HOLD;
    }

    private boolean isLink(CommandResult screen, int elementNo) {
        return screen.findItem(elementNo).filter(item -> item.kind() == ItemKind.LINK).isPresent()
            && screen.submissionTargets().stream().noneMatch(target -> target.elementNo() == elementNo);
    }

    private Check checkWrite(TaskRow task, BrowserCommand command, CommandPayload payload) {
        if (task.reconciliationRequired()) {
            return Check.HOLD;
        }
        if (!task.acceptsWrites() || !taskRows.isLatestApproved(
            command.getPlannedActionId(), task.id(), payload.planVersion(), payload.siteOrigin())) {
            return Check.NOT_APPROVED;
        }
        ApprovedPlanReader reader = approvedPlanReader.getIfAvailable();
        if (reader == null) {
            return Check.HOLD;
        }
        Optional<ApprovedPlan> plan = reader.findApproved(task.id(), payload.planVersion());
        if (plan.isEmpty()) {
            return Check.NOT_APPROVED;
        }
        CommandResult approved = findApprovedScreen(task.id(), plan.get()).orElse(null);
        CommandResult screen = findChosenScreen(command).orElse(null);
        if (approved == null || screen == null || !isSameForm(approved, screen)
            || isPlanUsedUp(command) || hasDuplicateLabel(plan.get())) {
            return Check.HOLD;
        }
        Set<Integer> submitNos = findSubmitNos(plan.get(), approved, screen);
        if (submitNos.isEmpty()) {
            return Check.HOLD;
        }
        Map<String, String> values = plan.get().fields().stream()
            .collect(Collectors.toMap(AskCall.Field::label, AskCall.Field::value));
        if (command.getType() == CommandType.INPUT) {
            return checkInput(payload, values, screen);
        }
        if (!submitNos.contains(payload.elementNo())) {
            return Check.OTHER_BUTTON;
        }
        return payload.expectedTarget().equals(plan.get().target())
            ? checkSubmit(payload, values, screen) : Check.HOLD;
    }

    private Optional<CommandResult> findApprovedScreen(long taskId, ApprovedPlan plan) {
        return commandRepository.findById(plan.screenCommandId())
            .filter(command -> command.getTaskId() == taskId && command.getStatus() == CommandStatus.DONE)
            .map(command -> command.getResult().result());
    }

    // 주소와 칸의 구성이 승인할 때와 같은지. 번호와 칸에 든 값은 바뀔 수 있음
    // 잘린 화면과 비밀번호 칸이 있는 화면은 항목만으로 구성을 알 수 없어 다른 것으로 봄. 비밀번호 칸은 항목에 없음
    private boolean isSameForm(CommandResult approved, CommandResult screen) {
        return !approved.screen().truncated() && !screen.screen().truncated()
            && !approved.screen().hasPasswordField() && !screen.screen().hasPasswordField()
            && approved.screen().url().equals(screen.screen().url())
            && approved.fields().equals(screen.fields());
    }

    // 지금 화면에서 승인한 제출 버튼과 이름, 제출 대상이 모두 같은 버튼의 번호
    private Set<Integer> findSubmitNos(ApprovedPlan plan, CommandResult approved, CommandResult screen) {
        Optional<String> label = findButtonLabel(approved, plan.submitNo());
        return screen.submissionTargets().stream()
            .map(ScreenTarget::elementNo)
            .filter(elementNo -> label.isPresent() && label.equals(findButtonLabel(screen, elementNo))
                && screen.findTarget(elementNo).equals(Optional.of(plan.target())))
            .collect(Collectors.toSet());
    }

    private Optional<String> findButtonLabel(CommandResult screen, int elementNo) {
        return screen.findItem(elementNo).filter(item -> item.kind() == ItemKind.BUTTON).map(ScreenItem::label);
    }

    // 뒤에 채울 칸까지 모두 승인한 항목이어야 함
    private Check checkInput(CommandPayload payload, Map<String, String> values, CommandResult screen) {
        ActCall.Input input = payload.inputs().getFirst();
        Set<String> labels = labelsOf(payload);
        return labels.size() == payload.inputs().size() && values.keySet().containsAll(labels) && isField(screen, input)
            ? new Check(Verdict.DELIVER, values.get(input.field()), null) : Check.HOLD;
    }

    // 승인한 값 전부를 비교하게 함
    // 값이 하나도 없는 제출은 그 사실을 알리고 승인받았는지 확인할 방법이 생길 때까지 전달하지 않음
    private Check checkSubmit(CommandPayload payload, Map<String, String> values, CommandResult screen) {
        Set<String> labels = labelsOf(payload);
        if (values.isEmpty() || labels.size() != payload.inputs().size() || !labels.equals(values.keySet())
            || !payload.inputs().stream().allMatch(input -> isField(screen, input))) {
            return Check.HOLD;
        }
        return new Check(Verdict.DELIVER, null, payload.inputs().stream()
            .map(input -> new ExpectedValue(input.elementNo(), input.field(), values.get(input.field())))
            .toList());
    }

    private Set<String> labelsOf(CommandPayload payload) {
        return payload.inputs().stream().map(ActCall.Input::field).collect(Collectors.toSet());
    }

    private boolean isField(CommandResult screen, ActCall.Input input) {
        return screen.findFieldNo(input.field()).equals(Optional.of(input.elementNo()));
    }

    // 항목 번호는 이 작업의 가장 최근 화면에서 고른 것만 유효
    private Optional<CommandResult> findChosenScreen(BrowserCommand command) {
        CommandPayload payload = command.getPayload();
        return commandRepository
            .findFirstByTaskIdAndStatusOrderByCommandNoDesc(command.getTaskId(), CommandStatus.DONE)
            .filter(latest -> latest.getId().equals(payload.screenCommandId()) && latest.getResult() != null)
            .map(latest -> latest.getResult().result())
            .filter(result -> result.screen() != null && result.screen().text() != null
                && payload.siteOrigin().equals(SiteOrigin.of(result.screen().url())));
    }

    // 이미 제출했거나, 결과를 모르거나, 새 승인이 필요한 실패로 끝났거나, 전달하지 못하고 만료된 쓰기가 같은 제안에 있는지
    // 화면이 승인할 때와 달라 보내지 않은 쓰기와, 여러 칸을 채우다 멈춘 쓰기도 포함. 화면이 돌아와도 새로 승인받아야 함 (계약 02)
    private boolean isPlanUsedUp(BrowserCommand command) {
        Instant now = Instant.now();
        List<BrowserCommand> commands = commandRepository.findByPlannedActionId(command.getPlannedActionId());
        return commands.stream()
            .filter(other -> !other.getId().equals(command.getId()))
            .anyMatch(other -> switch (other.getStatus()) {
                case DONE -> other.getType() == CommandType.CLICK || (other.hasMoreInputs()
                    && Stream.concat(commands.stream(), Stream.of(command)) // 지금 확인하는 명령이 그다음 칸일 수 있음
                        .noneMatch(next -> next.continuesInputsOf(other)));
                case FAILED -> !NOT_STARTED.contains(other.getErrorCode());
                case PENDING -> other.isExpired(now);
                case CANCELED -> other.getSentAt() != null;
                case SENT, TIMEOUT -> true;
            });
    }

    private boolean hasDuplicateLabel(ApprovedPlan plan) {
        return plan.fields().stream().map(AskCall.Field::label).distinct().count() != plan.fields().size();
    }
}
