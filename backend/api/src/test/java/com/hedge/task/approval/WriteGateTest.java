package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.ActCall.Input;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ToolErrorCode;
import com.hedge.task.approval.ApprovalBrowser.Item;
import com.hedge.task.approval.ApprovalBrowser.Outcome;
import com.hedge.task.approval.ApprovalBrowser.Screen;
import com.hedge.task.approval.ApprovalBrowser.Target;
import com.hedge.task.approval.ApprovedPlanService.ApprovedPlan;
import com.hedge.task.approval.PlanResultService.Report;
import com.hedge.task.approval.WriteDecision.Denied;
import com.hedge.task.approval.WriteDecision.Read;
import com.hedge.task.approval.WriteDecision.Write;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

// 승인 전 쓰기 차단과, 승인한 뒤의 실행과 결과
@Import(TestPorts.class)
class WriteGateTest extends ApprovalTestSupport {

    private static final ActCall SUBMIT_CLICK = ActCall.click(3);
    private static final ActCall FILL = ActCall.input(List.of(new Input(1, "이름"), new Input(2, "참석 날짜")));

    @Autowired
    WriteGate writeGate;

    @Autowired
    ApprovedPlanService approvedPlans;

    @Autowired
    PlanResultService results;

    @Autowired
    TestPorts.FakeBrowser browser;

    @BeforeEach
    void showForm() {
        TestPorts.QUEUE_FAILS.set(false);
        browser.screen = form(SUBMIT);
        browser.submitted = false;
        browser.outcome = Outcome.UNKNOWN;
    }

    @Test
    @DisplayName("승인하기 전에는 입력과 누르기를 모두 거절. 읽기와 이동은 가능")
    void deniesWriteBeforeApproval() {
        assertDenied(ToolErrorCode.NOT_APPROVED, SUBMIT_CLICK, FILL, ActCall.click(9));
        propose(TASK, PLAN);
        assertDenied(ToolErrorCode.NOT_APPROVED, SUBMIT_CLICK, FILL, ActCall.click(9));
        assertThat(findApproved(1)).isNull();

        assertThat(authorize(ActCall.scroll(ActCall.Direction.DOWN))).isInstanceOf(Read.class);
        assertThat(authorize(ActCall.open(SITE + "/meetup"))).isInstanceOf(Read.class);
        assertThat(authorize(ActCall.click(4))).as("링크").isInstanceOf(Read.class);
    }

    @Test
    @DisplayName("값이 붙은 주소는 사용자가 그대로 적은 것만 열고, 일부만 옮기거나 다른 주소 안에 든 것은 거절")
    void opensOnlyAddressWrittenByUser() {
        insertUserText("(" + FORM + "?id=12) 에서 https://a.com/?next=" + SITE + "/b?x=1 말고 " + SITE + "/c?y=2 로 해 줘");

        assertThat(authorize(ActCall.open(FORM + "?id=12"))).isInstanceOf(Read.class);
        assertThat(authorize(ActCall.open(SITE + "/c?y=2"))).isInstanceOf(Read.class);
        assertDenied(ToolErrorCode.NOT_APPROVED, ActCall.open(FORM + "?id=1"), ActCall.open(FORM + "?id=12&ok=1"),
            ActCall.open(SITE + "/b?x=1"), ActCall.open(FORM + "?name=김민수"));
        browser.screen = null;
        assertDenied(ToolErrorCode.NOT_APPROVED, ActCall.open(FORM + "?name=김민수"));
    }

    @Test
    @DisplayName("주소에 한글이 이어지면 값인지 조사인지 알 수 없어, 그 앞까지만 옮긴 주소는 거절")
    void deniesAddressCutBeforeKorean() {
        insertUserText(FORM + "?name=김민수&agree=no 열어 줘. 아니면 " + FORM + "?id=12에서 신청해 줘");

        assertDenied(ToolErrorCode.NOT_APPROVED, ActCall.open(FORM + "?name="), ActCall.open(FORM + "?name=김"),
            ActCall.open(FORM + "?name=김민수"), ActCall.open(FORM + "?id=12"));
        assertThat(authorize(ActCall.open(FORM + "?name=김민수&agree=no"))).isInstanceOf(Read.class);
    }

    @Test
    @DisplayName("GET 폼이 있는 화면에서 값이 붙은 주소를 여는 것은 사용자가 적었어도 제출일 수 있어 거절")
    void deniesSubmitByAddress() {
        insertUserText(FORM + "?name=김민수");
        browser.screen = form(new Target(3, FORM, "GET", "백엔드 모임 신청"));
        assertDenied(ToolErrorCode.NOT_APPROVED, ActCall.open(FORM + "?name=김민수"));
        assertThat(authorize(ActCall.open(FORM))).isInstanceOf(Read.class);

        // 이름을 알 수 없는 폼은 제출 대상 목록에 없고 버튼만 보임. 항목을 모르는 화면도 같음
        browser.screen = form();
        assertDenied(ToolErrorCode.NOT_APPROVED, ActCall.open(FORM + "?name=김민수"));
        browser.screen = new Screen(502, FORM, false, false, List.of(), null);
        assertDenied(ToolErrorCode.NOT_APPROVED, ActCall.open(FORM + "?name=김민수"));
    }

    @Test
    @DisplayName("제안, 승인 API, 실행 시작을 거치면 승인한 값과 대상으로만 쓰기를 허가")
    void allowsApprovedWrite() throws Exception {
        start();
        assertThat(taskStatus(TASK)).isEqualTo("EXECUTING");

        ApprovedPlan plan = findApproved(1);
        assertThat(plan.fields()).isEqualTo(PLAN.fields());
        assertThat(findApproved(2)).isNull();

        assertThat(authorize(FILL)).isEqualTo(new Write(plan.planId(), 1, plan.snapshot(), 502, null, FILL.inputs()));
        // 화면을 다시 읽어 번호가 밀려도 승인한 항목과 대상으로 다시 찾음
        browser.screen = new Screen(504, FORM, false, false,
            List.of(new Target(4, FORM, "POST", "백엔드 모임 신청")),
            List.of(new Item(1, "링크", "공지"), new Item(2, "입력칸", "이름"), new Item(3, "선택", "참석 날짜")));
        assertThat(authorize(ActCall.click(4))).isEqualTo(new Write(plan.planId(), 1, plan.snapshot(), 504, 4,
            List.of(new Input(2, "이름"), new Input(3, "참석 날짜"))));
    }

    @Test
    @DisplayName("승인하지 않은 항목, 다른 버튼, 달라진 화면에는 쓰지 않음")
    void deniesUnapprovedContent() throws Exception {
        start();
        assertDenied(ToolErrorCode.NOT_APPROVED, ActCall.click(9), ActCall.input(List.of(new Input(5, "이메일"))));
        assertDenied(ToolErrorCode.ELEMENT_NOT_FOUND, ActCall.input(List.of(new Input(2, "이름"))));

        for (Screen changed : List.of(
            form(new Target(3, FORM, "POST", "다른 모임")),
            form(new Target(3, FORM, "GET", "백엔드 모임 신청")),
            form(new Target(3, SITE + "/other", "POST", "백엔드 모임 신청")),
            form(),
            new Screen(502, SITE + "/other", false, false, List.of(SUBMIT), ITEMS),
            new Screen(502, FORM, true, false, List.of(SUBMIT), ITEMS),
            withFields(new Item(1, "입력칸", "이름")),
            withFields(new Item(1, "선택", "이름"), new Item(2, "선택", "참석 날짜")),
            withFields(new Item(1, "입력칸", "이름"), new Item(2, "선택", "참석 날짜"), new Item(5, "입력칸", "추천인")),
            new Screen(502, FORM, false, false, List.of(SUBMIT), null))) {
            browser.screen = changed;
            assertDenied(ToolErrorCode.SCREEN_CHANGED, SUBMIT_CLICK, FILL);
        }
        browser.screen = null;
        assertDenied(ToolErrorCode.SCREEN_CHANGED, SUBMIT_CLICK, FILL);
    }

    @Test
    @DisplayName("값이 바뀐 새 제안이 생기면 이전 승인으로 쓸 수 없음")
    void doesNotReuseOldApproval() throws Exception {
        start();
        jdbc.update("UPDATE tasks SET status = 'PLANNING'");
        propose(TASK, AskCall.plan("다시 확인", "백엔드 모임 신청",
            List.of(new AskCall.Field("이름", "이영희"), PLAN.fields().get(1)), PLAN.target(), 3, null));
        jdbc.update("UPDATE tasks SET status = 'EXECUTING'"); // 상태가 잘못 바뀌어도 승인은 되살아나지 않음
        assertDenied(ToolErrorCode.NOT_APPROVED, SUBMIT_CLICK, FILL);
        assertThat(findApproved(1)).isNull();
        assertThat(findApproved(2)).isNull();
    }

    @Test
    @DisplayName("허용 해제, 제출한 뒤, 결과를 모르는 중, 취소한 뒤에는 쓰지 않음")
    void deniesWriteAfterChange() throws Exception {
        start();
        jdbc.update("UPDATE site_permissions SET status = 'REVOKED'");
        assertDenied(ToolErrorCode.SITE_NOT_ALLOWED, SUBMIT_CLICK, FILL);
        jdbc.update("UPDATE site_permissions SET status = 'ALLOWED'");
        browser.submitted = true;
        assertDenied(ToolErrorCode.RESULT_UNKNOWN, SUBMIT_CLICK, FILL);
        browser.submitted = false;
        jdbc.update("UPDATE tasks SET reconciliation_required = TRUE");
        assertDenied(ToolErrorCode.RESULT_UNKNOWN, SUBMIT_CLICK, FILL);
        jdbc.update("UPDATE tasks SET reconciliation_required = FALSE, status = 'CANCELED'");
        assertDenied(ToolErrorCode.NOT_APPROVED, SUBMIT_CLICK, FILL);
    }

    @Test
    @DisplayName("승인이나 허용이 사라졌거나 다른 사건이 먼저 반영됐으면 실행을 시작하지 않음")
    void doesNotStartInvalidExecution() throws Exception {
        propose(TASK, PLAN);
        assertThat(startExecution(version(TASK))).isFalse();
        approve(1);
        assertThat(startExecution(version(TASK) - 1)).isFalse();
        jdbc.update("UPDATE site_permissions SET status = 'REVOKED'");
        assertThat(startExecution(version(TASK))).isFalse();
        jdbc.update("UPDATE site_permissions SET status = 'ALLOWED'");
        jdbc.update("UPDATE planned_actions SET status = 'CANCELED'");
        assertThat(startExecution(version(TASK))).isFalse();
        assertThat(taskStatus(TASK)).isEqualTo("APPROVED");
    }

    @Test
    @DisplayName("사이트에서 확인한 결과와 모델의 말이 같을 때만 RESULT 카드로 끝냄")
    void finishesWithEvidence() throws Exception {
        for (AskCall.Status status : AskCall.Status.values()) {
            resetData();
            start();
            browser.outcome = status == AskCall.Status.DONE ? Outcome.APPLIED : Outcome.NOT_APPLIED;
            assertThat(report(status)).isEqualTo(Report.FINISHED);
            assertThat(taskStatus(TASK)).isEqualTo(status == AskCall.Status.DONE ? "COMPLETED" : "FAILED");
            assertThat(planStatuses(TASK)).containsExactly(status.name());
            assertThat(number("""
                SELECT COUNT(*) FROM planned_actions p JOIN task_messages m ON m.task_id = p.task_id AND m.type = 'RESULT'
                WHERE p.executed_at IS NOT NULL AND m.payload = p.result AND m.payload ->> '$.status' = ?
                  AND JSON_EXTRACT(m.payload, '$.fields') = p.input_values
                """, status.name())).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("근거가 없거나 모델의 말과 다르면 카드 없이 확인이 필요한 작업으로 남기고 다시 쓰지 않음")
    void doesNotGuessResult() throws Exception {
        for (Outcome outcome : List.of(Outcome.UNKNOWN, Outcome.NOT_APPLIED)) {
            resetData();
            start();
            browser.outcome = outcome;
            assertThat(report(AskCall.Status.DONE)).isEqualTo(Report.UNKNOWN);
            assertThat(taskStatus(TASK)).isEqualTo("EXECUTING");
            assertThat(planStatuses(TASK)).containsExactly("APPROVED");
            assertThat(number("SELECT COUNT(*) FROM tasks WHERE reconciliation_required")).isEqualTo(1);
            assertThat(number("SELECT COUNT(*) FROM task_messages WHERE type = 'RESULT'")).isZero();
            assertThat(number("SELECT COUNT(*) FROM task_messages WHERE type = 'TEXT' AND payload IS NULL")).isEqualTo(1);
            assertDenied(ToolErrorCode.RESULT_UNKNOWN, SUBMIT_CLICK);
        }
    }

    @Test
    @DisplayName("결과를 몰랐던 작업도 나중에 확인되면 끝나고, 확인 중 표시가 지워짐")
    void finishesAfterReconciliation() throws Exception {
        start();
        assertThat(report(AskCall.Status.DONE)).isEqualTo(Report.UNKNOWN);
        browser.outcome = Outcome.APPLIED;
        assertThat(report(AskCall.Status.DONE)).isEqualTo(Report.FINISHED);
        assertThat(number("SELECT COUNT(*) FROM tasks WHERE status = 'COMPLETED' AND NOT reconciliation_required"))
            .isEqualTo(1);
    }

    @Test
    @DisplayName("끝난 작업은 늦게 온 결과로 바뀌지 않음")
    void ignoresLateResult() throws Exception {
        start();
        browser.outcome = Outcome.APPLIED;
        for (String end : List.of("CANCELED", "EXPIRED", "FAILED", "REJECTED", "COMPLETED")) {
            jdbc.update("UPDATE tasks SET status = ?", end);
            assertThat(report(AskCall.Status.DONE)).isEqualTo(Report.IGNORED);
            assertThat(taskStatus(TASK)).isEqualTo(end);
        }
        assertThat(planStatuses(TASK)).containsExactly("APPROVED");
        assertThat(number("SELECT COUNT(*) FROM task_messages WHERE type <> 'PLAN'")).isZero();
    }

    private static Screen withFields(Item... items) {
        return new Screen(502, FORM, false, false, List.of(SUBMIT), List.of(items));
    }

    private void start() throws Exception {
        propose(TASK, PLAN);
        approve(1);
        assertThat(startExecution(version(TASK))).isTrue();
    }

    private boolean startExecution(long version) {
        return transaction.execute(tx -> approvedPlans.startExecution(TASK, version));
    }

    private ApprovedPlan findApproved(int planVersion) {
        return transaction.execute(tx -> approvedPlans.findApproved(TASK, planVersion).orElse(null));
    }

    private Report report(AskCall.Status status) {
        long version = version(TASK);
        return transaction.execute(
            tx -> results.report(TASK, version, AskCall.result("신청 내역에서 확인했어요", "신청 결과", status)));
    }

    private WriteDecision authorize(ActCall call) {
        return transaction.execute(tx -> writeGate.authorize(TASK, call));
    }

    private void assertDenied(ToolErrorCode errorCode, ActCall... calls) {
        for (ActCall call : calls) {
            assertThat(authorize(call)).as(call.toString()).isEqualTo(new Denied(errorCode));
        }
    }

    private void insertUserText(String text) {
        jdbc.update("""
            INSERT INTO task_messages (user_id, task_id, role, type, content, created_at)
            VALUES (1, ?, 'USER', 'TEXT', ?, NOW(6))
            """, TASK, text);
    }
}
