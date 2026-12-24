package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.AskCall.Field;
import com.hedge.task.approval.ApprovalBrowser.Item;
import com.hedge.task.approval.ApprovalBrowser.Screen;
import com.hedge.task.approval.ApprovalBrowser.Target;
import com.hedge.task.approval.PlanProposalService.Outcome;
import com.hedge.task.approval.PlanProposalService.Proposal;
import com.hedge.task.approval.PlanSnapshot.FormField;
import java.util.Arrays;
import java.util.List;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.IllegalTransactionStateException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Import(TestPorts.class)
class PlanProposalTest extends ApprovalTestSupport {

    @Autowired
    TestPorts.FakeBrowser browser;

    @BeforeEach
    void showForm() {
        browser.screen = form(SUBMIT);
        browser.submitted = false;
    }

    @Test
    @DisplayName("확인한 제안은 PENDING과 PLAN 카드로 저장되고 24시간 동안 승인을 기다림")
    void savesVerifiedPlan() {
        assertThat(propose(TASK, PLAN)).isEqualTo(new Proposal(Outcome.SAVED, 1));

        assertThat(planStatuses(TASK)).containsExactly("PENDING");
        assertThat(number("""
            SELECT COUNT(*) FROM planned_actions WHERE site_permission_id = 51 AND target_url = ? AND title = ?
              AND JSON_EXTRACT(input_values, '$[0].value') = '김민수' AND approved_at IS NULL
            """, FORM, PLAN.title())).isEqualTo(1);
        assertThat(taskStatus(TASK)).isEqualTo("AWAITING_APPROVAL");
        assertThat(number("""
            SELECT COUNT(*) FROM tasks WHERE expires_at BETWEEN NOW(6) + INTERVAL 1435 MINUTE AND NOW(6) + INTERVAL 1445 MINUTE
            """)).isEqualTo(1);
        assertThat(queued()).isZero();
    }

    @Test
    @DisplayName("카드의 공개 항목은 계약의 예제와 같고, 확인한 대상은 snapshot에만 저장됨")
    void storesCardOfContract() {
        propose(TASK, PLAN);

        JsonNode card = JsonMapper.builder().build().readTree(
            jdbc.queryForObject("SELECT payload FROM task_messages WHERE type = 'PLAN'", String.class));
        JsonNode expected = FIXTURES.at("/cards/PLAN");
        TreeSet<String> keys = new TreeSet<>(expected.propertyNames());
        keys.add("snapshot");
        assertThat(new TreeSet<>(card.propertyNames())).isEqualTo(keys);
        expected.propertyNames().forEach(name -> assertThat(card.get(name)).isEqualTo(expected.get(name)));
        assertThat(JsonMapper.builder().build().treeToValue(card.get("snapshot"), PlanSnapshot.class))
            .isEqualTo(new PlanSnapshot(PERMISSION, SITE, FORM, 502, 3, FORM, "POST", "백엔드 모임 신청",
                List.of(new FormField("입력칸", "이름"), new FormField("선택", "참석 날짜"))));
        // 결과 카드의 항목도 계약과 같아야 함
        assertThat(Arrays.stream(ResultCard.class.getRecordComponents()).map(c -> c.getName()))
            .containsExactlyInAnyOrderElementsOf(FIXTURES.at("/cards/RESULT").propertyNames());
    }

    @Test
    @DisplayName("제출 대상을 확인할 수 없거나 칸 이름이 겹치거나 없으면 PLAN 대신 HANDOFF를 저장")
    void handsOffUnsupportedForm() {
        List<Item> twoNames = List.of(new Item(1, "입력칸", "이름"), new Item(2, "선택", "참석 날짜"), new Item(5, "입력칸", "이름"));
        for (Screen screen : List.of(
            form(),
            form(new Target(4, FORM, "POST", "백엔드 모임 신청")),
            form(new Target(3, FORM, "POST", null)),
            form(new Target(3, FORM, "dialog", "백엔드 모임 신청")),
            form(new Target(3, "https://evil.example/apply", "POST", "백엔드 모임 신청")),
            form(SUBMIT, new Target(3, FORM, "POST", "다른 모임")),
            new Screen(502, FORM, false, false, List.of(SUBMIT), twoNames))) {
            resetData();
            browser.screen = screen;
            assertHandedOff(PLAN);
        }
        resetData();
        browser.screen = new Screen(502, FORM, false, false, List.of(SUBMIT), List.of(new Item(1, "입력칸", "이름 없음")));
        assertHandedOff(plan(List.of(new Field("이름 없음", "김민수")), PLAN.target(), 3));
        resetData();
        browser.screen = form(SUBMIT);
        assertHandedOff(plan(PLAN.fields(), PLAN.target(), null));
    }

    @Test
    @DisplayName("화면에 있는 칸을 빠뜨린 제안은 사용자가 모르는 값이 제출될 수 있어 저장하지 않음")
    void refusesPlanWithoutEveryField() {
        assertThat(propose(TASK, plan(List.of(PLAN.fields().getFirst()), PLAN.target(), 3)))
            .isEqualTo(new Proposal(Outcome.PLAN_MISMATCH, null));

        // 제안에 없는 칸이라도 이름이 겹치면 어느 칸이 빠졌는지 알릴 수 없음
        browser.screen = new Screen(502, FORM, false, false, List.of(SUBMIT), List.of(
            new Item(1, "입력칸", "이름"), new Item(2, "선택", "참석 날짜"), new Item(5, "입력칸", "연락처"), new Item(6, "입력칸", "연락처")));
        assertHandedOff(PLAN);
    }

    @Test
    @DisplayName("다시 제안하다가 HANDOFF로 넘어가면 이전 승인도 더는 쓸 수 없음")
    void handOffDropsOldApproval() {
        propose(TASK, PLAN);
        jdbc.update("UPDATE planned_actions SET status = 'APPROVED', approved_at = NOW(6)");
        jdbc.update("UPDATE tasks SET status = 'PLANNING'");
        browser.screen = form();
        assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.HANDED_OFF);
        assertThat(planStatuses(TASK)).containsExactly("SUPERSEDED");
    }

    private void assertHandedOff(AskCall plan) {
        assertThat(propose(TASK, plan)).as(String.valueOf(browser.screen)).isEqualTo(new Proposal(Outcome.HANDED_OFF, null));
        assertThat(taskStatus(TASK)).isEqualTo("AWAITING_INPUT");
        assertThat(planStatuses(TASK)).isEmpty();
        assertThat(number("""
            SELECT COUNT(*) FROM task_messages WHERE type = 'HANDOFF' AND payload ->> '$.reason' = 'BLOCKED'
              AND payload ->> '$.siteOrigin' = ?
            """, SITE)).isEqualTo(1);
    }

    @Test
    @DisplayName("화면을 믿을 수 없거나 모델이 적은 내용이 화면과 다르면 아무것도 저장하지 않음")
    void refusesUnverifiedPlan() {
        for (Screen screen : List.of(
            new Screen(502, FORM, true, false, List.of(SUBMIT), ITEMS),
            new Screen(502, FORM, false, true, List.of(SUBMIT), ITEMS),
            new Screen(502, "about:blank", false, false, List.of(SUBMIT), ITEMS))) {
            browser.screen = screen;
            assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.SCREEN_NOT_VERIFIED);
        }
        browser.screen = null;
        assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.SCREEN_NOT_VERIFIED);

        browser.screen = new Screen(502, FORM, false, false, List.of(SUBMIT), null); // 항목 목록을 보내지 않는 예전 앱
        assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.PLAN_MISMATCH);
        browser.screen = form(SUBMIT);
        for (AskCall plan : List.of(
            plan(PLAN.fields(), "다른 모임", 3),
            plan(PLAN.fields(), null, 3),
            plan(List.of(), PLAN.target(), 3),
            plan(List.of(new Field("이메일", "a@b.c")), PLAN.target(), 3),
            plan(List.of(new Field("신청하기", "버튼은 칸이 아님")), PLAN.target(), 3))) {
            assertThat(propose(TASK, plan)).isEqualTo(new Proposal(Outcome.PLAN_MISMATCH, null));
        }
        assertThat(planStatuses(TASK)).isEmpty();
        assertThat(taskStatus(TASK)).isEqualTo("PLANNING");
        assertThat(number("SELECT COUNT(*) FROM task_messages")).isZero();
    }

    private static AskCall plan(List<Field> fields, String target, Integer submitNo) {
        return AskCall.plan("이렇게 할까요?", "백엔드 모임 신청", fields, target, submitNo, null);
    }

    @Test
    @DisplayName("허용하지 않은 사이트, 바뀐 작업, 결과를 모르는 쓰기가 있는 작업에는 제안하지 않음")
    void refusesWrongState() {
        jdbc.update("UPDATE site_permissions SET status = 'REVOKED'");
        assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.SITE_NOT_ALLOWED);
        jdbc.update("UPDATE site_permissions SET status = 'ALLOWED'");

        assertThat(transaction.execute(tx -> proposals.propose(TASK, 99, PLAN)).outcome()).isEqualTo(Outcome.TASK_CHANGED);
        browser.submitted = true;
        assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.WRITE_NOT_SETTLED);
        browser.submitted = false;
        jdbc.update("UPDATE tasks SET reconciliation_required = TRUE");
        assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.WRITE_NOT_SETTLED);
        jdbc.update("UPDATE tasks SET reconciliation_required = FALSE, status = 'CANCELED'");
        assertThat(propose(TASK, PLAN).outcome()).isEqualTo(Outcome.TASK_CHANGED);

        assertThat(planStatuses(TASK)).isEmpty();
        assertThatThrownBy(() -> proposals.propose(TASK, 0, PLAN)).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    @DisplayName("같은 실행이 두 번 반영돼도 제안은 하나. 다시 제안하면 이전 제안을 대체하고 버전이 커짐")
    void replacesOldPlan() {
        long version = version(TASK);
        propose(TASK, PLAN);
        assertThat(transaction.execute(tx -> proposals.propose(TASK, version, PLAN)).outcome())
            .isEqualTo(Outcome.TASK_CHANGED);

        for (String oldStatus : List.of("PENDING", "APPROVED")) {
            jdbc.update("UPDATE planned_actions SET status = ? WHERE status = 'PENDING'", oldStatus);
            jdbc.update("UPDATE tasks SET status = 'PLANNING'");
            propose(TASK, PLAN);
        }
        assertThat(planStatuses(TASK)).containsExactly("SUPERSEDED", "SUPERSEDED", "PENDING");
    }
}
