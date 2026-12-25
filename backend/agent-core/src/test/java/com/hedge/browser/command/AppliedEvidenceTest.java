package com.hedge.browser.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.Page;
import com.hedge.browser.command.ApprovedPlanReader.ApprovedPlan;
import com.hedge.browser.command.CommandResult.ItemKind;
import com.hedge.browser.command.CommandResult.ScreenItem;
import com.hedge.browser.command.CommandResult.ScreenTarget;
import com.hedge.browser.command.CommandResult.Status;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AppliedEvidenceTest {

    private static final String SITE = "https://example.com";
    private static final String FORM = SITE + "/meetup/apply";
    private static final String URL = SITE + "/meetup/applications/1";
    private static final String TITLE = "신청이 완료되었습니다"; // practice/server.mjs의 성공 화면
    private static final List<AskCall.Field> APPROVED = List.of(
        new AskCall.Field("이름", "김민수"), new AskCall.Field("신청 이유", "[1] 순위로  참석"),
        new AskCall.Field("동의", "선택함"));
    private static final String SHOWN = "신청 내역: 김민수, (1) 순위로 참석, 동의함";

    @Test
    @DisplayName("승인한 값이 모두 보이고 링크만 남았는지 확인. 체크박스는 표시가 달라 비교하지 않음")
    void acceptsScreenWithEveryValue() {
        assertThat(isShown(SHOWN, false, false, List.of(), ItemKind.LINK)).isTrue();
    }

    @Test
    @DisplayName("값이 하나라도 없거나, 잘렸거나, 비밀번호 칸이 있거나, 제출할 수 있거나, 칸이나 버튼이 남았으면 인정하지 않음")
    void rejectsWeakEvidence() {
        assertThat(isShown("신청 내역: 김민수", false, false, List.of(), ItemKind.LINK)).isFalse();
        assertThat(isShown(SHOWN, true, false, List.of(), ItemKind.LINK)).isFalse();
        assertThat(isShown(SHOWN, false, true, List.of(), ItemKind.LINK)).isFalse();
        assertThat(isShown(SHOWN, false, false,
            List.of(new ScreenTarget(1, new SubmissionTarget(URL, "POST", "신청"))), ItemKind.LINK)).isFalse();
        assertThat(isShown(SHOWN, false, false, List.of(), ItemKind.TEXT)).isFalse();
        assertThat(isShown(SHOWN, false, false, List.of(), ItemKind.BUTTON)).isFalse();
    }

    @Test
    @DisplayName("비교할 값이 체크박스나 한 글자뿐이면 우연히 보일 수 있어 인정하지 않음")
    void rejectsValuesTooCommonToProve() {
        CommandResult screen = screen("선택함 1", false, false, List.of(), ItemKind.LINK);

        assertThat(AppliedEvidence.isShown(screen, List.of(new AskCall.Field("동의", "선택함")))).isFalse();
        assertThat(AppliedEvidence.isShown(screen, List.of(new AskCall.Field("인원", "1")))).isFalse();
    }

    // ───── 이 제출이 반영됐는지 ─────

    @Test
    @DisplayName("승인한 신청 폼을 제출해 연 화면과 다시 읽은 화면이 같은 신청 번호의 성공 화면이면 반영된 것으로 봄")
    void confirmsKnownResultPage() {
        assertThat(confirms(SITE, FORM, page(URL, TITLE), page(URL, TITLE))).isTrue();
    }

    @Test
    @DisplayName("사이트, 제출 대상, 연 화면, 다시 읽은 화면 중 하나라도 다르면 인정하지 않음")
    void confirmsNothingElse() {
        CommandResult result = page(URL, TITLE);
        assertThat(confirms("https://example.co", FORM, result, result)).isFalse();
        assertThat(confirms(SITE, SITE + "/meetup/cancel", result, result)).isFalse();
        assertThat(confirms(SITE, "https://other.test/meetup/apply", result, result)).isFalse();
        for (CommandResult other : List.of(
            page(SITE + "/meetup/applications/2", TITLE), page(URL + "/", TITLE), page(URL + "?id=1", TITLE),
            page(URL + "#top", TITLE), page(FORM, TITLE), page(SITE + "/meetup/applications", TITLE),
            page(SITE + ".evil.test/meetup/applications/1", TITLE), page(URL, "신청 실패"), page(URL, null),
            screen(URL, TITLE, "신청 내역", false, false, List.of(), ItemKind.LINK),
            screen(URL, TITLE, SHOWN, true, false, List.of(), ItemKind.LINK))) {
            assertThat(confirms(SITE, FORM, result, other)).isFalse();
            assertThat(confirms(SITE, FORM, other, result)).isFalse();
        }
    }

    private static boolean confirms(String site, String actionUrl, CommandResult opened, CommandResult reread) {
        return AppliedEvidence.confirms(site, new ApprovedPlan(
            APPROVED, new SubmissionTarget(actionUrl, "POST", "백엔드 모임 신청"), 1, 2), opened, reread);
    }

    private static CommandResult page(String url, String title) {
        return screen(url, title, SHOWN, false, false, List.of(), ItemKind.LINK);
    }

    private static boolean isShown(
        String text, boolean truncated, boolean password, List<ScreenTarget> targets, ItemKind kind
    ) {
        return AppliedEvidence.isShown(screen(text, truncated, password, targets, kind), APPROVED);
    }

    private static CommandResult screen(
        String text, boolean truncated, boolean password, List<ScreenTarget> targets, ItemKind kind
    ) {
        return screen(URL, TITLE, text, truncated, password, targets, kind);
    }

    private static CommandResult screen(
        String url, String title, String text, boolean truncated, boolean password, List<ScreenTarget> targets,
        ItemKind kind
    ) {
        return new CommandResult(Status.DONE, null, new Page(url, title, text, truncated, password), targets,
            List.of(new ScreenItem(1, kind, "내역")));
    }
}
