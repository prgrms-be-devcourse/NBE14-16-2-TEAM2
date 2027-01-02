package com.hedge.task;

import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.LoopResult.Answered;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.loop.LoopResult.Stopped;
import com.hedge.agent.loop.ToolStep;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ToolCall;
import com.hedge.task.ToolHistorySource.CompletedStep;
import com.hedge.task.approval.ApprovalBrowser;
import com.hedge.task.approval.ApprovalSites;
import com.hedge.task.approval.ApprovedPlanService;
import com.hedge.task.approval.PlanProposalService;
import com.hedge.task.approval.PlanProposalService.Outcome;
import com.hedge.task.approval.PlanResultService;
import com.hedge.task.approval.PlanResultService.Report;
import com.hedge.task.queue.TaskRun;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 워커가 루프를 부르기 전과 후에 하는 일. 둘 다 짧은 트랜잭션이고 루프는 그 사이에 트랜잭션 없이 실행됨.
 *
 * <p>같은 번호의 실행이 겹치거나(워커가 죽은 것으로 잘못 판단된 경우) 루프가 도는 동안 취소되면, 먼저 반영된 쪽이
 * version을 올리므로 나머지 결과는 버려짐.
 *
 * <p>READ_COMMITTED인 이유: 제안을 바꾸는 UPDATE가 아직 제안이 없는 작업의 인덱스 틈을 잠그면, 서로 다른 작업의 첫 제안끼리
 * 교착될 수 있음. 승인, 명령 전달, 허용 해제와도 같음.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class TaskRunService {

    private static final String FAILED_TEXT = "요청을 처리하지 못했어요. 잠시 후 다시 요청해 주세요.";
    private static final String LIMIT_TEXT = "한 번에 처리할 수 있는 양을 넘어서 멈췄어요. 요청을 나눠서 다시 보내 주세요.";
    private static final String NOT_SUBMITTED_TEXT = "승인한 내용을 제출하지 않고 멈췄어요. 다시 요청해 주세요.";
    private static final String UNKNOWN_TEXT = "사이트에 반영됐는지 확인하지 못했어요. 사이트에서 직접 확인해 주세요.";

    private final TaskRepository taskRepository;
    private final TaskMessageRepository messageRepository;
    private final PlannedActionRepository plannedActionRepository;
    private final MessageWriter messageWriter;
    private final TaskScreens taskScreens;
    private final ObjectProvider<ToolHistorySource> historySources;
    private final ObjectProvider<PhoneCommandIssuer> phoneCommandIssuer;
    private final ApprovedPlanService approvedPlanService;
    private final PlanProposalService planProposalService;
    private final PlanResultService planResultService;
    private final ObjectProvider<ApprovalBrowser> approvalBrowser;
    private final ApprovalSites approvalSites;

    // 진행권 확보. 이미 처리됐거나 취소된 실행이면 빈 값. 승인이 더는 유효하지 않으면 작업을 끝내고 빈 값
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Optional<LoopInput> start(TaskRun run) {
        Task task = lockCurrent(run).orElse(null);
        if (task == null) {
            return Optional.empty();
        }
        if (task.getStatus() == TaskStatus.APPROVED
            && !approvedPlanService.startExecution(task.getId(), run.version())) {
            fail(task, "APPROVAL_NOT_VALID", NOT_SUBMITTED_TEXT);
            return Optional.empty();
        }
        task.begin();
        return Optional.of(new LoopInput(
            task.getId(), task.getOriginalRequest(), findHistory(task.getId()), findAllowedUrl(task.getId())));
    }

    // 루프의 결과 반영. 그 사이 작업이 바뀌었으면 아무것도 저장하지 않고 false
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean apply(TaskRun run, LoopResult result) {
        Optional<Task> current = lockCurrent(run);
        current.ifPresent(task -> {
            switch (result) {
                case Answered answered -> answer(task, answered.content());
                case Stopped stopped -> fail(task, stopped.reason().name(),
                    stopped.reason() == Stopped.Reason.MODEL_CALL_LIMIT ? LIMIT_TEXT : FAILED_TEXT);
                case RunOnPhone phone -> runOnPhone(task, phone.call());
                case AskUser ask -> ask(task, ask.call());
            }
        });
        return current.isPresent();
    }

    // 다시 실행해도 계속 실패한 작업. 끝내지 않으면 앱에 진행 중으로 계속 남음
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void giveUp(TaskRun run) {
        lockCurrent(run).ifPresent(task -> fail(task, "WORKER_ERROR", FAILED_TEXT));
    }

    private Optional<Task> lockCurrent(TaskRun run) {
        return taskRepository.findByIdForUpdate(run.taskId())
            .filter(task -> task.getStatus().isRunnable() && task.getVersion() == run.version());
    }

    private List<ToolStep> findHistory(long taskId) {
        return historySources.stream()
            .flatMap(source -> source.findCompleted(taskId).stream())
            .sorted(Comparator.comparing(CompletedStep::completedAt))
            .map(CompletedStep::step)
            .toList();
    }

    // 사이트를 허용받으려고 멈춘 주소. 답하기 전에는 작업이 실행되지 않으므로 마지막 카드면 이미 답한 것
    private String findAllowedUrl(long taskId) {
        return messageRepository.findFirstByTaskIdAndRoleOrderByIdDesc(taskId, MessageRole.AGENT)
            .filter(message -> message.getType() == MessageType.SITE_PERMISSION)
            .map(message -> new Card(message.getType(), message.getContent(), message.getPayload()))
            .flatMap(card -> phoneCommandIssuer.getObject().findAllowedUrl(taskId, card))
            .orElse(null);
    }

    // 승인을 받아 놓고 제출하지 않았거나 반영 여부를 모르면 모델의 글이 사실과 다를 수 있어 서버가 아는 것만 알림
    private void answer(Task task, String content) {
        if (hasUnsettledWrite(task) || hasApprovedPlan(task)) {
            fail(task, "NOT_SUBMITTED", NOT_SUBMITTED_TEXT);
            return;
        }
        task.moveTo(TaskStatus.COMPLETED);
        taskScreens.clear(task.getId());
        messageWriter.writeAgentText(task, content);
    }

    private void runOnPhone(Task task, ToolCall call) {
        task.moveTo(task.getStatus()); // 결과를 기다리는 동안 이 실행이 다시 반영되지 않게 함
        taskRepository.flush(); // 구현이 SQL로 작업을 읽어도 바뀐 번호가 보이게 함
        phoneCommandIssuer.getObject().issue(task.toRef(), call);
    }

    private void ask(Task task, AskCall call) {
        switch (call.type()) {
            case QUESTION -> messageWriter.showCard(task, Card.question(call.content(), call.options()));
            case HANDOFF -> findCurrentOrigin(task).ifPresentOrElse(
                origin -> messageWriter.showCard(task, Card.handoff(call.content(), call.handoffReason(), origin)),
                () -> fail(task, "SITE_UNKNOWN", FAILED_TEXT));
            case PLAN -> propose(task, call);
            case RESULT -> reportResult(task, call);
        }
    }

    // 최근 화면의 사이트
    private Optional<String> findCurrentOrigin(Task task) {
        return Optional.ofNullable(task.getDeviceId())
            .flatMap(deviceId -> approvalBrowser.getObject().findLatestScreen(task.getId(), deviceId))
            .flatMap(screen -> approvalSites.originOf(screen.url()));
    }

    // 확인하지 못한 제안은 승인 카드로 보여 주지 않음
    private void propose(Task task, AskCall call) {
        if (hasUnsettledWrite(task)) {
            fail(task, "WRITE_NOT_SETTLED", FAILED_TEXT);
            return;
        }
        if (task.getStatus() == TaskStatus.EXECUTING) { // 제출하기 전에 화면이나 값이 달라져 다시 승인받음
            task.moveTo(TaskStatus.PLANNING);
            taskRepository.flush();
        }
        Outcome outcome = planProposalService.propose(task.getId(), task.getVersion(), call).outcome();
        if (outcome != Outcome.SAVED && outcome != Outcome.HANDED_OFF) {
            fail(task, outcome.name(), FAILED_TEXT);
        }
    }

    // 모델이 말한 결과만으로 성공이나 실패를 정하지 않음
    private void reportResult(Task task, AskCall call) {
        boolean unsettled = hasUnsettledWrite(task);
        if (task.getStatus() == TaskStatus.EXECUTING && (unsettled || call.status() == AskCall.Status.FAILED)) {
            if (planResultService.report(task.getId(), task.getVersion(), call) == Report.IGNORED) {
                throw new IllegalStateException("Task changed without the task lock: " + task.getId());
            }
        } else if (hasApprovedPlan(task)) {
            fail(task, "NOT_SUBMITTED", NOT_SUBMITTED_TEXT);
        } else if (!unsettled && call.status() == AskCall.Status.FAILED) {
            task.end(TaskStatus.FAILED, "AGENT_REPORTED_FAILURE");
            taskScreens.clear(task.getId());
            messageWriter.writeAgentText(task, call.content());
        } else {
            fail(task, "RESULT_NOT_VERIFIED", FAILED_TEXT);
        }
    }

    // 쓰기의 반영 여부를 모르면 실패로 단정하지 않고 확인이 필요한 상태로 둠. 확인을 이어 가는 처리는 HEDGEV2-40, 41에서 추가
    private void fail(Task task, String reason, String text) {
        log.warn("Task {} stopped: {}", task.getId(), reason);
        if (hasUnsettledWrite(task)) {
            messageWriter.writeAgentText(task, UNKNOWN_TEXT);
            task.hold();
            return;
        }
        task.end(TaskStatus.FAILED, reason);
        plannedActionRepository.cancel(task.getId(), EnumSet.of(PlanStatus.PENDING, PlanStatus.APPROVED));
        taskScreens.clear(task.getId());
        messageWriter.writeAgentText(task, text);
    }

    // 제출했거나 반영 여부를 모르는 쓰기가 있고 결과가 아직 확정되지 않음
    private boolean hasUnsettledWrite(Task task) {
        ApprovalBrowser browser = approvalBrowser.getIfAvailable(); // 명령을 만드는 구현이 없으면 보낸 쓰기도 없음
        return task.isReconciliationRequired() || browser != null && browser.mayHaveSubmitted(task.getId());
    }

    private boolean hasApprovedPlan(Task task) {
        return plannedActionRepository.existsByTaskIdAndStatus(task.getId(), PlanStatus.APPROVED);
    }
}
