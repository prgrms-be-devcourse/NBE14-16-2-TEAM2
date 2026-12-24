package com.hedge.task.approval;

import com.hedge.agent.tool.AskCall;
import com.hedge.task.approval.ApprovalBrowser.Screen;
import com.hedge.task.approval.ApprovalBrowser.Target;
import com.hedge.task.approval.ApprovalPlans.StoredPlan;
import com.hedge.task.approval.ApprovalTasks.LockedTask;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 모델의 PLAN을 서버가 아는 화면과 권한으로 확인한 뒤에만 승인 카드로 저장
@Service
@RequiredArgsConstructor
public class PlanProposalService {

    static final Duration ANSWER_TIME = Duration.ofHours(24);
    private static final int MAX_URL = 2048;
    private static final String HANDOFF_TEXT = "이 화면은 제가 대신 제출할 수 없어요. 직접 진행한 뒤 계속을 눌러 주세요.";

    private final ApprovalPorts ports;

    public enum Outcome {
        SAVED, // PLAN 카드를 저장하고 승인을 기다림
        HANDED_OFF, // 서버가 대신 제출할 수 없는 화면이라 PLAN 대신 HANDOFF 카드를 저장함
        // 아래는 아무것도 저장하지 않음. 앱에는 보내지 않음
        TASK_CHANGED, // 그 사이 취소됐거나 다른 실행이 먼저 반영됨
        WRITE_NOT_SETTLED, // 이미 제출했거나 반영 여부를 모르는 쓰기가 있음
        SCREEN_NOT_VERIFIED, // 화면이 없거나, 잘렸거나, 비밀번호 칸이 있음
        SITE_NOT_ALLOWED,
        PLAN_MISMATCH // 화면은 확인했지만 모델이 적은 대상이나 항목이 화면과 다르거나 빠짐. 보낼 값이 없는 제안도 포함
    }

    // planVersion은 SAVED일 때만 있음
    public record Proposal(Outcome outcome, Integer planVersion) {
    }

    /**
     * 제안을 저장하고 작업을 AWAITING_APPROVAL로 바꿈. 이전 제안은 승인했더라도 더는 쓸 수 없음.
     * SAVED와 HANDED_OFF가 아니면 아무것도 바꾸지 않으므로, 작업을 어떻게 이어 갈지는 호출한 쪽이 정해야 함.
     *
     * <p>호출하는 트랜잭션은 READ_COMMITTED이거나 작업 행을 가장 먼저 잠가야 함.
     *
     * @param expectedVersion 루프를 시작할 때의 tasks.version
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public Proposal propose(long taskId, long expectedVersion, AskCall plan) {
        if (plan.type() != AskCall.Type.PLAN) {
            throw new IllegalArgumentException("PLAN이 아닙니다: " + plan.type());
        }
        LockedTask task = ports.tasks().lock(taskId).orElse(null);
        if (task == null || !task.is("PLANNING") || task.version() != expectedVersion) {
            return new Proposal(Outcome.TASK_CHANGED, null);
        }
        if (task.reconciliationRequired() || ports.browser().mayHaveSubmitted(taskId)) {
            return new Proposal(Outcome.WRITE_NOT_SETTLED, null);
        }
        Screen screen = Optional.ofNullable(task.deviceId())
            .flatMap(deviceId -> ports.browser().findLatestScreen(taskId, deviceId))
            .filter(found -> !found.truncated() && !found.hasPasswordField())
            .filter(found -> found.url() != null && found.url().length() <= MAX_URL)
            .orElse(null);
        String siteOrigin = screen == null ? null : ports.sites().originOf(screen.url()).orElse(null);
        if (siteOrigin == null) {
            return new Proposal(Outcome.SCREEN_NOT_VERIFIED, null);
        }
        Long sitePermissionId = ports.sites().findAllowedId(task.userId(), siteOrigin).orElse(null);
        if (sitePermissionId == null) {
            return new Proposal(Outcome.SITE_NOT_ALLOWED, null);
        }
        Target target = screen.findTarget(plan.submitNo()).filter(found -> isUsable(found, siteOrigin)).orElse(null);
        if (target == null || screen.hasAmbiguousField()) {
            ports.plans().supersede(taskId);
            ports.tasks().handOff(taskId, HANDOFF_TEXT, AskCall.HandoffReason.BLOCKED, siteOrigin);
            return new Proposal(Outcome.HANDED_OFF, null);
        }
        if (!target.contextLabel().equals(plan.target()) || !hasEveryField(screen, plan.fields())) {
            return new Proposal(Outcome.PLAN_MISMATCH, null);
        }
        return save(task, plan, new PlanSnapshot(
            sitePermissionId, siteOrigin, screen.url(), screen.commandId(), target.elementNo(), target.actionUrl(),
            target.method(), target.contextLabel(), PlanSnapshot.formOf(screen)));
    }

    private Proposal save(LockedTask task, AskCall plan, PlanSnapshot snapshot) {
        int planVersion = ports.plans().findLatest(task.taskId()).map(StoredPlan::planVersion).orElse(0) + 1;
        ports.plans().supersede(task.taskId());
        ports.plans().save(task.taskId(), planVersion, snapshot, plan.title(), plan.fields(), plan.reason());
        ports.tasks().awaitApproval(
            task.taskId(), plan.content(),
            PlanCard.of(planVersion, snapshot, plan.title(), plan.fields(), plan.reason()),
            Instant.now().plus(ANSWER_TIME));
        return new Proposal(Outcome.SAVED, planVersion);
    }

    // 다른 사이트로 보내는 폼은 허용받지 않은 곳에 값을 전달하므로 막음
    private boolean isUsable(Target target, String siteOrigin) {
        return target.contextLabel() != null && !target.contextLabel().isBlank()
            && ("POST".equals(target.method()) || "GET".equals(target.method()))
            && ports.sites().originOf(target.actionUrl()).filter(siteOrigin::equals).isPresent();
    }

    // 카드에 없는 칸도 함께 제출되므로 화면의 칸과 제안의 항목이 정확히 같아야 함. 어느 폼의 칸인지는 계약에 없어 화면 전체를 비교.
    // 값 없는 제출은 그 사실을 알리고 승인받는 방법이 아직 없어 막음
    static boolean hasEveryField(Screen screen, List<AskCall.Field> fields) {
        return !fields.isEmpty() && !screen.hasAmbiguousField() && fields.size() == screen.fields().size()
            && fields.stream().allMatch(field -> screen.findField(field.label()).isPresent());
    }
}
