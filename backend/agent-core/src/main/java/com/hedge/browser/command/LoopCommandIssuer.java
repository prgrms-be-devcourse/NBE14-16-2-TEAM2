package com.hedge.browser.command;

import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.ToolCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.browser.command.BrowserCommandService.Issued;
import com.hedge.browser.command.DeliveryGuard.Verdict;
import com.hedge.browser.permission.SiteAccess;
import com.hedge.browser.permission.SiteOrigin;
import com.hedge.browser.permission.SitePermissionCard;
import com.hedge.browser.permission.SitePermissionService;
import com.hedge.task.Card;
import com.hedge.task.EventOutcome;
import com.hedge.task.MessageType;
import com.hedge.task.PhoneCommandIssuer;
import com.hedge.task.TaskRef;
import com.hedge.task.TaskStateService;
import com.hedge.task.approval.WriteDecision;
import com.hedge.task.approval.WriteDecision.Denied;
import com.hedge.task.approval.WriteDecision.Read;
import com.hedge.task.approval.WriteDecision.Write;
import com.hedge.task.approval.WriteGate;
import java.util.Map;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 루프가 고른 도구 호출을 폰의 명령으로 저장. 쓰기인지와 승인한 내용과 같은지는 WriteGate가 먼저 정함.
 *
 * <p>보낼 수 없는 호출은 예외가 아니라 실패한 도구 호출로 기록하고 루프를 다시 실행함. 예외를 던지면 같은 호출이 이유를 모른 채
 * 다시 실행됨. 루프가 계속 잘못 골라도 모델 호출 횟수의 한도에서 멈춤.
 */
@Component
@RequiredArgsConstructor
class LoopCommandIssuer implements PhoneCommandIssuer {

    // 허용 카드의 서버 내부용 항목. 열려던 주소와 카드를 만들 때의 마지막 명령 번호
    static final String CARD_URL = "url";
    private static final String CARD_LAST_COMMAND_NO = "lastCommandNo";

    private final BrowserCommandService commandService;
    private final BrowserCommandRepository commandRepository;
    private final TaskRows taskRows;
    private final SitePermissionService sitePermissionService;
    private final TaskStateService taskStateService;
    private final WriteGate writeGate;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void issue(TaskRef task, ToolCall call) {
        switch (call) {
            case ReadCall ignored -> readOnCurrentSite(task, CommandType.READ, null);
            case ActCall act -> act(task, act);
            default -> throw new IllegalArgumentException("폰에서 실행하는 도구가 아닙니다.");
        }
    }

    // 시각으로 비교하면 카드를 만든 워커와 결과를 받은 API의 시계가 다를 때 이미 연 주소를 다시 열 수 있음
    @Override
    public Optional<String> findAllowedUrl(long taskId, Card card) {
        return Integer.valueOf(commandRepository.findLastCommandNo(taskId)).equals(card.payload().get(CARD_LAST_COMMAND_NO))
            ? Optional.of((String) card.payload().get(CARD_URL)) : Optional.empty();
    }

    private void act(TaskRef task, ActCall call) {
        WriteDecision decision = writeGate.authorize(task.taskId(), call);
        switch (decision) {
            // 쓰려는 화면이 승인할 때와 다르면 그 승인은 폐기. 읽기는 여기서 SCREEN_CHANGED가 되지 않음
            case Denied denied -> deny(task, call, denied.errorCode(), denied.errorCode() == ToolErrorCode.SCREEN_CHANGED
                ? taskRows.findLatestApprovedPlanId(task.taskId()).orElseThrow() : null);
            case Write write -> write(task, call, write);
            case Read ignored -> {
                switch (call.type()) {
                    case OPEN -> open(task, call.url());
                    case SCROLL -> readOnCurrentSite(task, CommandType.SCROLL, call.direction());
                    case CLICK -> followLink(task, call);
                    case INPUT -> throw new IllegalStateException("INPUT은 항상 쓰기입니다.");
                }
            }
        }
    }

    private void open(TaskRef task, String url) {
        SiteAccess access = sitePermissionService.checkForShare(task.userId(), url);
        CommandPayload payload = CommandPayload.open(access.siteOrigin(), url);
        switch (access.decision()) {
            case BLOCKED -> deny(task, null, CommandType.OPEN, payload, ResultErrorCode.SITE_NOT_ALLOWED);
            case NEEDS_PERMISSION -> askPermission(task, access.card(), url);
            case ALLOWED -> issueOrDeny(task, CommandType.OPEN, payload, ResultErrorCode.SITE_NOT_ALLOWED);
        }
    }

    // 허용하면 다음 실행이 모델을 부르지 않고 카드의 주소를 열고, 거절하면 이 주소를 열지 못한 것으로 기록함
    private void askPermission(TaskRef task, SitePermissionCard card, String url) {
        EventOutcome outcome = taskStateService.askUser(task.taskId(), task.version(), new Card(
            MessageType.SITE_PERMISSION, card.content(),
            Map.of("siteOrigin", card.siteOrigin(), "options", card.options(), CARD_URL, url,
                CARD_LAST_COMMAND_NO, commandRepository.findLastCommandNo(task.taskId()))));
        if (outcome != EventOutcome.ACCEPTED) {
            throw new IllegalStateException("Permission card not saved: " + outcome);
        }
    }

    private void readOnCurrentSite(TaskRef task, CommandType type, ActCall.Direction direction) {
        String siteOrigin = findCurrentSite(task.taskId()).orElse(null);
        CommandPayload payload = type == CommandType.READ
            ? CommandPayload.read(siteOrigin) : CommandPayload.scroll(siteOrigin, direction);
        // 연 페이지가 없으면 읽을 화면도 없음
        issueOrDeny(task, type, payload,
            siteOrigin == null ? ResultErrorCode.PAGE_LOAD_FAILED : ResultErrorCode.SITE_NOT_ALLOWED);
    }

    private void followLink(TaskRef task, ActCall call) {
        BrowserCommand latest = findLatestScreen(task.taskId()).orElseThrow();
        issueOrDeny(task, CommandType.CLICK, CommandPayload.link(
            SiteOrigin.of(latest.getResult().result().screen().url()), latest.getId(), call.elementNo()),
            ResultErrorCode.SITE_NOT_ALLOWED);
    }

    // 승인을 이미 썼거나 화면이 승인할 때와 달라 보낼 수 없으면 새로 승인받아야 함. 버튼만 잘못 골랐으면 승인은 그대로 둠
    private void write(TaskRef task, ActCall call, Write write) {
        String siteOrigin = write.approved().siteOrigin();
        CommandPayload payload = call.type() == ActCall.Type.INPUT
            ? CommandPayload.input(siteOrigin, write.planVersion(), write.screenCommandId(), write.inputs())
            : CommandPayload.submit(siteOrigin, write.planVersion(), write.screenCommandId(), write.submitNo(),
                write.inputs(), ApprovedPlanAdapter.targetOf(write.approved()));
        Issued issued = commandService.tryIssue(task.taskId(), write.planId(), typeOf(call), payload);
        if (issued.commandId() == null) {
            deny(task, call, ToolErrorCode.NOT_APPROVED,
                issued.verdict() == Verdict.OTHER_BUTTON ? null : write.planId());
        }
    }

    // 읽기
    private void issueOrDeny(TaskRef task, CommandType type, CommandPayload payload, ResultErrorCode errorCode) {
        if (commandService.tryIssue(task.taskId(), null, type, payload).commandId() == null) {
            deny(task, null, type, payload, errorCode);
        }
    }

    private void deny(TaskRef task, ActCall call, ToolErrorCode errorCode, Long discardedPlanId) {
        CommandPayload payload = new CommandPayload(
            findCurrentSite(task.taskId()).orElse(null), null, call.url(), call.direction(), null, call.elementNo(),
            call.inputs(), null);
        deny(task, discardedPlanId, typeOf(call), payload, ResultErrorCode.valueOf(errorCode.name()));
    }

    private void deny(
        TaskRef task, Long discardedPlanId, CommandType type, CommandPayload payload, ResultErrorCode errorCode
    ) {
        commandService.saveDenied(task.taskId(), discardedPlanId, type, payload, errorCode);
        EventOutcome outcome = taskStateService.resume(task.taskId(), task.version());
        if (outcome != EventOutcome.ACCEPTED) {
            throw new IllegalStateException("Task not resumed after a denied call: " + outcome);
        }
    }

    // 최근 화면의 사이트. 화면이 없으면 마지막 명령의 사이트
    private Optional<String> findCurrentSite(long taskId) {
        return findLatestScreen(taskId).map(command -> SiteOrigin.of(command.getResult().result().screen().url()))
            .or(() -> commandRepository.findFirstByTaskIdOrderByCommandNoDesc(taskId)
                .map(command -> command.getPayload().siteOrigin()));
    }

    private Optional<BrowserCommand> findLatestScreen(long taskId) {
        return commandRepository.findFirstByTaskIdAndStatusOrderByCommandNoDesc(taskId, CommandStatus.DONE)
            .filter(command -> command.findScreen().isPresent());
    }

    private static CommandType typeOf(ActCall call) {
        return CommandType.valueOf(call.type().name());
    }
}
