package com.hedge.browser.command;

import com.hedge.agent.tool.ActCall;
import com.hedge.browser.command.DeliveryGuard.Check;
import com.hedge.browser.command.DeliveryGuard.Verdict;
import com.hedge.browser.command.TaskRows.CommandOwner;
import com.hedge.browser.command.TaskRows.TaskRow;
import com.hedge.browser.permission.SiteOrigin;
import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// READ_COMMITTED인 이유: 잠금을 기다리는 동안 다른 요청이 저장한 내용까지 읽어야 함
@Service
@RequiredArgsConstructor
public class BrowserCommandService {

    private final BrowserCommandRepository commandRepository;
    private final TaskRows taskRows;
    private final DeliveryGuard deliveryGuard;
    private final ObjectProvider<TaskFollowUp> taskFollowUp;

    /**
     * 명령 저장. 작업 상태를 바꾸는 트랜잭션 안에서만 호출. 쓰기면 plannedActionId가 필수.
     * 그 트랜잭션은 READ_COMMITTED이거나 작업 행을 가장 먼저 잠가야 함. 아니면 잠그기 전의 화면과 번호를 읽을 수 있음.
     *
     * @throws IllegalStateException 지금 전달할 수 없는 명령. 저장하지 않음
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Long issue(long taskId, Long plannedActionId, CommandType type, CommandPayload payload) {
        Issued issued = tryIssue(taskId, plannedActionId, type, payload);
        if (issued.commandId() == null) {
            throw new IllegalStateException("Browser command not issued: " + type);
        }
        return issued.commandId();
    }

    // commandId는 저장하지 않았으면 null
    record Issued(Verdict verdict, Long commandId) {
    }

    // 지금 전달할 수 없는 명령이면 저장하지 않고 이유만 돌려줌. 나머지는 issue와 같음
    @Transactional(propagation = Propagation.MANDATORY)
    Issued tryIssue(long taskId, Long plannedActionId, CommandType type, CommandPayload payload) {
        TaskRow task = taskRows.lockTask(taskId).orElseThrow();
        BrowserCommand command = newCommand(taskId, plannedActionId, type, payload);
        Verdict verdict = deliveryGuard.check(task, command).verdict();
        return new Issued(verdict, verdict == Verdict.DELIVER ? commandRepository.save(command).getId() : null);
    }

    // 보내지 않고 거절한 도구 호출을 기록. 루프가 다음 실행에서 실패한 이유를 보고 다른 방법을 고르게 함
    // discardedPlanId가 있으면 그 승인으로는 더 쓰지 않음. 제안의 상태는 새 제안을 저장할 때 SUPERSEDED로 바뀜
    @Transactional(propagation = Propagation.MANDATORY)
    void saveDenied(
        long taskId, Long discardedPlanId, CommandType type, CommandPayload payload, ResultErrorCode errorCode
    ) {
        taskRows.lockTask(taskId).orElseThrow();
        commandRepository.saveAndFlush(BrowserCommand.denied(taskId, discardedPlanId,
            commandRepository.findLastCommandNo(taskId) + 1, type, payload, errorCode, Instant.now()));
    }

    // 이 폰이 실행할 명령 하나. 결과를 받지 못한 명령이 있으면 만료될 때까지 같은 명령만 다시 전달
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<ClaimedCommand> claim(long userId, long deviceId) {
        if (!taskRows.lockDevice(userId, deviceId)) {
            throw new BusinessException(BrowserCommandErrorCode.DEVICE_NOT_REGISTERED);
        }
        // 결과를 받아도 작업을 이어서 진행할 수 없으면 전달하지 않음
        TaskFollowUp followUp = taskFollowUp.getIfAvailable();
        if (followUp == null) {
            return Optional.empty();
        }
        // 권한 행을 잠그기 전에 작업을 모두 잠금. 권한 철회와 순서가 엇갈리면 교착이 생김
        Map<Long, TaskRow> tasks = new HashMap<>();
        for (Long taskId : commandRepository.findUnfinishedTaskIds(userId, deviceId, Instant.now())) {
            tasks.put(taskId, taskRows.lockTask(taskId).orElseThrow());
        }
        // 잠금을 기다리는 동안 바뀐 내용까지 보이도록 명령은 잠근 뒤에 읽음
        List<BrowserCommand> commands = commandRepository.findUnfinished(userId, deviceId, Instant.now());
        if (!commands.isEmpty() && commands.getFirst().getStatus() == CommandStatus.SENT) {
            commands = commands.subList(0, 1);
        }
        Set<Long> heldTasks = new HashSet<>(); // 앞 명령을 건너뛰고 다음 명령을 먼저 보내지 않음
        for (BrowserCommand command : commands) {
            TaskRow task = tasks.get(command.getTaskId());
            if (task == null || heldTasks.contains(task.id())) { // null이면 그 사이 명령이 생긴 작업. 다음 요청에서 전달
                continue;
            }
            Check check = Long.valueOf(deviceId).equals(task.deviceId())
                ? deliveryGuard.check(task, command) : Check.HOLD;
            if (check.verdict() == Verdict.DELIVER && commandRepository.markSent(command.getId(), Instant.now()) == 1) {
                return Optional.of(toClaimed(command, check));
            }
            if (check.verdict() == Verdict.NOT_APPROVED
                && commandRepository.cancelNotApproved(command.getId(), Instant.now()) == 1) {
                followUp.onCommandFinished(task.id(), command.getId());
            }
            heldTasks.add(task.id());
        }
        return Optional.empty();
    }

    // 같은 결과를 다시 보내면 아무것도 바꾸지 않고 성공. 처음 저장한 결과는 덮어쓰지 않음
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void saveResult(long userId, long deviceId, long commandId, CommandResult result) {
        CommandOwner owner = taskRows.findOwner(commandId, userId, deviceId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        TaskRow task = taskRows.lockTask(owner.taskId()).orElseThrow();
        // 권한 행을 명령 행보다 먼저 잠금
        boolean keepsScreen = !task.isEnded() // 반영 여부를 확인할 작업이어도 끝났으면 화면은 저장하지 않음
            && result.errorCode() != ResultErrorCode.SITE_NOT_ALLOWED
            && result.screen() != null
            && Objects.equals(owner.siteOrigin(), SiteOrigin.of(result.screen().url())) // 거절한 호출에는 사이트가 없을 수 있음
            && deliveryGuard.isSiteAllowed(userId, owner.siteOrigin());
        BrowserCommand command = commandRepository.findByIdForUpdate(commandId).orElseThrow();
        if (command.getSentAt() == null) {
            throw new BusinessException(BrowserCommandErrorCode.INVALID_STATE);
        }
        String digest = ResultDigest.of(result);
        if (command.getResult() != null) {
            if (!command.getResult().digest().equals(digest)) {
                throw new BusinessException(BrowserCommandErrorCode.BROWSER_RESULT_CONFLICT);
            }
            return;
        }
        Instant now = Instant.now();
        CommandResult stored = keepsScreen ? result : result.withoutScreenContent();
        if (command.getStatus() != CommandStatus.SENT || command.isExpired(now)) {
            command.keepLateResult(digest, stored);
            return;
        }
        command.complete(digest, stored, now);
        commandRepository.flush(); // 이어지는 코드가 SQL로 읽어도 저장한 결과가 보이게 함
        if (task.needsResult()) {
            // 연결된 구현이 없으면 예외. 결과만 저장되고 작업이 멈추는 것보다 폰이 다시 보내는 편이 안전함
            TaskFollowUp followUp = taskFollowUp.getObject();
            if (!keepsScreen || !issueNextInput(task, command)) {
                followUp.onCommandFinished(task.id(), commandId);
            }
        }
    }

    // 한 번에 고른 칸이 남았으면 방금 받은 화면에서 번호를 다시 찾아 다음 칸의 명령을 저장. 승인한 화면과 달라졌으면 false
    private boolean issueNextInput(TaskRow task, BrowserCommand done) {
        CommandPayload payload = done.getPayload();
        if (done.getStatus() != CommandStatus.DONE || done.getType() != CommandType.INPUT || payload.inputs().size() == 1) {
            return false;
        }
        List<ActCall.Input> rest = new ArrayList<>(payload.inputs().subList(1, payload.inputs().size()));
        Optional<Integer> elementNo = done.getResult().result().findFieldNo(rest.getFirst().field());
        if (elementNo.isEmpty()) {
            return false;
        }
        rest.set(0, new ActCall.Input(elementNo.get(), rest.getFirst().field()));
        BrowserCommand next = newCommand(task.id(), done.getPlannedActionId(), CommandType.INPUT,
            CommandPayload.input(payload.siteOrigin(), payload.planVersion(), done.getId(), rest));
        if (deliveryGuard.check(task, next).verdict() != Verdict.DELIVER) {
            return false;
        }
        commandRepository.save(next);
        return true;
    }

    // 작업 행을 잠근 뒤에 호출해야 번호가 겹치지 않음
    private BrowserCommand newCommand(long taskId, Long plannedActionId, CommandType type, CommandPayload payload) {
        return new BrowserCommand(
            taskId, plannedActionId, commandRepository.findLastCommandNo(taskId) + 1, type, payload, Instant.now());
    }

    private ClaimedCommand toClaimed(BrowserCommand command, Check check) {
        CommandPayload payload = command.getPayload();
        return new ClaimedCommand(
            command.getId(), command.getTaskId(), command.getCommandNo(), command.getType(), command.isWrite(),
            payload.planVersion(), payload.siteOrigin(), payload.url(), payload.screenCommandId(), payload.elementNo(),
            command.getType() == CommandType.INPUT ? payload.inputs().getFirst().field() : null,
            check.value(), payload.direction(), check.expectedValues(), command.getExpiresAt(),
            payload.expectedTarget());
    }
}
