package com.hedge.browser.command;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.Page;
import com.hedge.browser.command.CommandResult.ItemKind;
import com.hedge.browser.command.CommandResult.ScreenItem;
import com.hedge.browser.command.CommandResult.ScreenTarget;
import com.hedge.browser.command.CommandResult.Status;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AppliedEvidenceTest {

    private static final String URL = "https://example.com/meetup/applications/1";
    private static final List<AskCall.Field> APPROVED = List.of(
        new AskCall.Field("이름", "김민수"), new AskCall.Field("신청 이유", "[1] 순위로  참석"),
        new AskCall.Field("동의", "선택함"));
    private static final String SHOWN = "신청 내역: 김민수, (1) 순위로 참석, 동의함";

    @Test
    @DisplayName("승인한 값이 모두 보이고 링크만 남은 화면이면 반영된 것으로 봄. 체크박스는 표시가 달라 비교하지 않음")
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

    private static boolean isShown(
        String text, boolean truncated, boolean password, List<ScreenTarget> targets, ItemKind kind
    ) {
        return AppliedEvidence.isShown(screen(text, truncated, password, targets, kind), APPROVED);
    }

    private static CommandResult screen(
        String text, boolean truncated, boolean password, List<ScreenTarget> targets, ItemKind kind
    ) {
        return new CommandResult(Status.DONE, null, new Page(URL, "신청 완료", text, truncated, password), targets,
            List.of(new ScreenItem(1, kind, "내역")));
    }
}
