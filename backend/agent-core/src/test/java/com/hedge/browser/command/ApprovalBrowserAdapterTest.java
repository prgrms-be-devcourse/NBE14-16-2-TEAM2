package com.hedge.browser.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.Page;
import com.hedge.browser.command.ApprovedPlanReader.ApprovedPlan;
import com.hedge.browser.command.CommandResult.ItemKind;
import com.hedge.browser.command.CommandResult.ScreenItem;
import com.hedge.browser.command.CommandResult.Status;
import com.hedge.browser.permission.SitePermissionService;
import com.hedge.task.approval.ApprovalBrowser.Outcome;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

// 정상 신청과 똑같은 화면에서 조건을 하나씩 바꿔 봄
class ApprovalBrowserAdapterTest {

    private static final long TASK = 35;
    private static final long PLAN = 71;
    private static final String SITE = "https://example.com";
    private static final SubmissionTarget TARGET = new SubmissionTarget(SITE + "/meetup/apply", "POST", "백엔드 모임 신청");
    private static final CommandResult SUCCESS = new CommandResult(Status.DONE, null,
        new Page(SITE + "/meetup/applications/1", "신청이 완료되었습니다", "이름 김민수\n[1] 신청 내역 보기 링크", false, false),
        List.of(), List.of(new ScreenItem(1, ItemKind.LINK, "신청 내역 보기")));

    private final BrowserCommandRepository repository = mock();
    private final ApprovedPlanReader plans = mock();
    private final SitePermissionService sites = mock();
    private final ApprovalBrowserAdapter adapter = new ApprovalBrowserAdapter(repository, plans, sites);

    private final BrowserCommand submit = new BrowserCommand(TASK, PLAN, 1, CommandType.CLICK,
        CommandPayload.submit(SITE, 1, 1, 2, List.of(new ActCall.Input(1, "이름")), TARGET), Instant.now());
    private final BrowserCommand reread =
        new BrowserCommand(TASK, null, 2, CommandType.READ, CommandPayload.read(SITE), Instant.now());

    @BeforeEach
    void setUp() {
        when(sites.isPracticeSite(SITE)).thenReturn(true);
        when(plans.findApproved(anyLong(), anyInt())).thenReturn(Optional.of(
            new ApprovedPlan(List.of(new AskCall.Field("이름", "김민수")), TARGET, 1, 2)));
        when(repository.findByPlannedActionId(any())).thenReturn(List.of(submit));
        when(repository.findByTaskIdOrderByCommandNo(any())).thenReturn(List.of(submit, reread));
    }

    @Test
    @DisplayName("연습용 사이트에서 제출로 연 성공 화면을 다시 읽었으면 반영됨")
    void appliedOnPracticeSite() {
        submit.complete("a", SUCCESS, Instant.now());
        reread.complete("b", SUCCESS, Instant.now());

        assertThat(adapter.findOutcome(PLAN)).isEqualTo(Outcome.APPLIED);
    }

    @Test
    @DisplayName("주소의 경로와 제목까지 같아도 연습용으로 설정한 사이트가 아니면 알 수 없음")
    void unknownOnOtherSite() {
        when(sites.isPracticeSite(SITE)).thenReturn(false);
        submit.complete("a", SUCCESS, Instant.now());
        reread.complete("b", SUCCESS, Instant.now());

        assertThat(adapter.findOutcome(PLAN)).isEqualTo(Outcome.UNKNOWN);
    }

    @Test
    @DisplayName("제출 결과가 늦었거나, 다시 읽지 않았거나, 화면을 지웠으면 알 수 없음. 반영되지 않은 것으로 보지도 않음")
    void unknownWithoutScreens() {
        submit.keepLateResult("a", SUCCESS);
        reread.complete("b", SUCCESS, Instant.now());
        assertThat(adapter.findOutcome(PLAN)).isEqualTo(Outcome.UNKNOWN);

        submit.complete("a", SUCCESS, Instant.now());
        when(repository.findByTaskIdOrderByCommandNo(any())).thenReturn(List.of(submit));
        assertThat(adapter.findOutcome(PLAN)).isEqualTo(Outcome.UNKNOWN);

        when(repository.findByTaskIdOrderByCommandNo(any())).thenReturn(List.of(submit, reread));
        submit.removeScreen();
        submit.removeScreen(); // 두 번 지워도 같음
        assertThat(submit.getResult().digest()).isEqualTo("a");
        assertThat(submit.getResult().result().screen().url()).isEqualTo(SITE);
        assertThat(adapter.findOutcome(PLAN)).isEqualTo(Outcome.UNKNOWN);
    }
}
