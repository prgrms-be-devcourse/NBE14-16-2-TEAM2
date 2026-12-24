package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.CommandResult;
import com.hedge.browser.permission.SitePermissionCard;
import com.hedge.browser.permission.SitePermissionErrorCode;
import com.hedge.common.error.BusinessException;
import com.hedge.task.EventOutcome;
import com.hedge.task.approval.ApprovalErrorCode;
import com.hedge.task.queue.TaskRun;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;

// 실제 구현끼리 겹치는 경우. 교착이나 예상하지 못한 예외는 그대로 실패로 드러남
class ConcurrentFlowTest extends IntegrationTestSupport {

    private static final int ROUNDS = 10;

    PracticePhone phone;

    @BeforeEach
    void createPhone() {
        phone = newPhone();
    }

    @Test
    @DisplayName("같은 실행을 여러 워커가 겹쳐 처리해도 명령은 하나만 생김")
    void issuesOneCommandAcrossWorkers() throws Exception {
        allowSite(phone.userId);
        long taskId = request(phone);
        TaskRun run = takeQueued(taskId);

        together(Collections.nCopies(4, () -> {
            agentRunner.run(run);
            return null;
        }));

        assertThat(commands(taskId)).containsExactly("OPEN PENDING -");
    }

    @Test
    @DisplayName("폰의 요청이 겹쳐도 같은 명령 하나만 전달하고, 겹친 결과는 한 번만 반영")
    void deliversAndAppliesOnce() throws Exception {
        allowSite(phone.userId);
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));

        List<Optional<ClaimedCommand>> claimed = together(Collections.nCopies(4, phone::claim));
        assertThat(claimed).allMatch(Optional::isPresent);
        assertThat(claimed.stream().map(found -> found.orElseThrow().commandId()).distinct()).hasSize(1);

        ClaimedCommand open = claimed.getFirst().orElseThrow();
        CommandResult result = phone.execute(open);
        together(Collections.nCopies(4, () -> {
            phone.send(open, result);
            return null;
        }));
        assertThat(queued(taskId)).hasSize(1);
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("승인과 해제가 겹치면 해제가 이기거나 409로 보류되고, 해제된 사이트에 살아 있는 승인은 남지 않음")
    void revokesAgainstApproval() throws Exception {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        long siteId = siteId(phone.userId);

        List<String> results = together(List.of(
            outcomeOf(() -> approve(phone, taskId, 1)),
            outcomeOf(() -> revocationService.revoke(phone.userId, siteId))));

        assertThat(results.getFirst()).isIn("OK", ApprovalErrorCode.INVALID_STATE.name());
        assertThat(results.getLast()).isEqualTo("OK"); // 아직 실행을 시작하지 않았으므로 보류하지 않음
        assertThat(status(taskId)).isEqualTo("CANCELED");
        assertThat(plans(taskId)).containsExactly("CANCELED");
        drive(phone, taskId); // 승인이 먼저 등록한 실행이 남아 있어도
        assertThat(phone.submitted).isEmpty();
        assertThat(status(taskId)).isEqualTo("CANCELED");
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("승인한 내용을 실행하는 중에는 쓰기 전달과 겹쳐도 해제가 409로 보류되고 허용이 그대로 남음")
    void revokesAgainstWriteDelivery() throws Exception {
        allowSite(phone.userId);
        long taskId = requestUntilPlan(phone);
        approve(phone, taskId, 1);
        agentRunner.run(takeQueued(taskId));
        assertThat(commands(taskId).getLast()).isEqualTo("INPUT PENDING -");
        long siteId = siteId(phone.userId);

        List<String> results = together(List.of(
            () -> phone.claim().isPresent() ? "SENT" : "NONE",
            outcomeOf(() -> revocationService.revoke(phone.userId, siteId))));

        // 전달하기 전이어도 EXECUTING이면 보류하는 지금의 동작. 계약 02와 Notion이 달라 팀 결정이 필요함
        assertThat(results).containsExactly("SENT", SitePermissionErrorCode.EXECUTION_IN_PROGRESS.name());
        assertThat(text("SELECT status FROM site_permissions WHERE id = ?", siteId)).isEqualTo("ALLOWED");
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("읽기 전달과 해제가 겹쳐도 해제한 뒤에는 새 명령을 만들거나 전달하지 않음")
    void revokesAgainstReadDelivery() throws Exception {
        allowSite(phone.userId);
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        long siteId = siteId(phone.userId);

        List<Object> results = together(List.of(phone::claim, () -> {
            revocationService.revoke(phone.userId, siteId);
            return "OK";
        }));

        Optional<?> claimed = (Optional<?>) results.getFirst();
        if (claimed.isEmpty()) {
            assertThat(commands(taskId)).containsExactly("OPEN CANCELED SITE_NOT_ALLOWED");
            assertThat(status(taskId)).isEqualTo("CANCELED");
        } else {
            ClaimedCommand open = (ClaimedCommand) claimed.get();
            assertThat(phone.claim()).isEmpty();
            phone.send(open, phone.execute(open));
            drive(phone, taskId);
            assertThat(commands(taskId)).containsExactly("OPEN DONE -");
            assertThat(number("SELECT COUNT(*) FROM browser_commands WHERE task_id = ? AND result LIKE '%신청하기%'",
                taskId)).isZero();
        }
        assertThat(plans(taskId)).isEmpty();
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("루프가 제안을 저장하는 동안 해제해도 해제된 사이트의 제안이 승인 가능한 채로 남지 않음")
    void revokesAgainstProposal() throws Exception {
        allowSite(phone.userId);
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        phone.step();
        TaskRun run = takeQueued(taskId);
        long siteId = siteId(phone.userId);

        together(List.of(outcomeOf(() -> agentRunner.run(run)),
            outcomeOf(() -> revocationService.revoke(phone.userId, siteId))))
            .forEach(result -> assertThat(result).isEqualTo("OK"));

        assertThat(plans(taskId)).doesNotContain("PENDING", "APPROVED");
        assertThat(status(taskId)).isIn("CANCELED", "FAILED");
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("서로 다른 작업의 첫 제안을 동시에 저장해도 교착되지 않음")
    void savesFirstPlansTogether() throws Exception {
        allowSite(phone.userId);
        PracticePhone other = newPhone(phone.userId);
        long first = readyToPropose(phone);
        long second = readyToPropose(other);

        List<Callable<String>> runs = List.of(first, second).stream()
            .map(this::takeQueued)
            .map(run -> outcomeOf(() -> agentRunner.run(run)))
            .toList();
        assertThat(together(runs)).containsOnly("OK");

        assertThat(plans(first)).containsExactly("PENDING");
        assertThat(plans(second)).containsExactly("PENDING");
    }

    @RepeatedTest(ROUNDS)
    @DisplayName("두 폰에서 같은 사이트를 처음 허용하는 답이 겹쳐도 교착 없이 둘 다 이어지고, 같은 답은 한 번만 반영")
    void answersTogether() throws Exception {
        PracticePhone other = newPhone(phone.userId);
        long first = request(phone);
        long second = request(other);
        drive(phone, first);
        drive(other, second);
        long card = pendingMessageId(first);
        Callable<EventOutcome> answerFirst = () -> answerService.answer(
            phone.userId, phone.deviceId, first, card, SitePermissionCard.ALLOW);

        List<EventOutcome> outcomes = together(List.of(
            answerFirst, answerFirst, () -> answer(other, second, SitePermissionCard.ALLOW)));

        assertThat(outcomes.subList(0, 2)).containsExactlyInAnyOrder(EventOutcome.ACCEPTED, EventOutcome.STALE);
        assertThat(outcomes.getLast()).isEqualTo(EventOutcome.ACCEPTED);
        assertThat(number("SELECT COUNT(*) FROM site_permissions WHERE user_id = ?", phone.userId)).isEqualTo(1);
        assertThat(queued(first)).hasSize(1);
        assertThat(queued(second)).hasSize(1);
    }

    private long readyToPropose(PracticePhone phone) {
        long taskId = request(phone);
        agentRunner.run(takeQueued(taskId));
        assertThat(phone.step()).isTrue();
        return taskId;
    }

    // 정해진 거절이면 오류 코드, 그 밖의 예외는 그대로 던짐
    private static Callable<String> outcomeOf(Runnable action) {
        return () -> {
            try {
                action.run();
                return "OK";
            } catch (BusinessException e) {
                return ((Enum<?>) e.getErrorCode()).name();
            }
        };
    }
}
