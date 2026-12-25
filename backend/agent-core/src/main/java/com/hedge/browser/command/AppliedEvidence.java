package com.hedge.browser.command;

import com.hedge.agent.tool.AskCall;
import com.hedge.browser.command.ApprovedPlanReader.ApprovedPlan;
import com.hedge.browser.command.CommandResult.ItemKind;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 승인한 제출이 사이트에 반영됐다는 근거가 되는 화면인지. 근거가 부족하면 성공으로 단정하지 않음.
 *
 * <p>어떤 화면을 완료로 볼지는 계약에 아직 없음. 승인한 값이 보이고 링크만 남은 것은 잠긴 폼, 인증 대기, 실패 화면도 같으므로
 * 성공 화면을 알고 있는 연습용 사이트(practice/server.mjs)의 신청만 인정함. 이 사이트는 신청을 저장한 뒤에만 신청 번호가 붙은
 * 주소로 옮기므로, 제출 명령이 연 화면이 그 주소이면 이 제출의 결과임.
 */
final class AppliedEvidence {

    private static final String FORM_PATH = "/meetup/apply";
    private static final Pattern RESULT_PATH = Pattern.compile("/meetup/applications/[1-9][0-9]*");
    private static final String RESULT_TITLE = "신청이 완료되었습니다";

    private static final Set<String> CHECKBOX_VALUES = Set.of("선택함", "선택 안 함"); // 화면마다 다르게 표시함

    private AppliedEvidence() {
    }

    /**
     * @param practiceOrigin 연습용 사이트
     * @param opened         제출 명령이 연 화면
     * @param reread         그 뒤에 마지막으로 다시 읽은 화면
     */
    static boolean confirms(String practiceOrigin, ApprovedPlan plan, CommandResult opened, CommandResult reread) {
        return plan.target().actionUrl().equals(practiceOrigin + FORM_PATH)
            && isResultPage(practiceOrigin, opened) && isShown(opened, plan.fields())
            && reread.screen().url().equals(opened.screen().url())
            && isResultPage(practiceOrigin, reread) && isShown(reread, plan.fields());
    }

    private static boolean isResultPage(String practiceOrigin, CommandResult result) {
        String url = result.screen().url();
        return url.startsWith(practiceOrigin)
            && RESULT_PATH.matcher(url.substring(practiceOrigin.length())).matches()
            && RESULT_TITLE.equals(result.screen().title());
    }

    // 승인한 값이 모두 보이고 더 누르거나 입력할 것이 없는지. 이것만으로는 반영됐다고 볼 수 없음
    static boolean isShown(CommandResult screen, List<AskCall.Field> approved) {
        String text = normalize(screen.screen().text());
        List<String> values = approved.stream().map(field -> normalize(field.value()))
            .filter(value -> !value.isEmpty() && !CHECKBOX_VALUES.contains(value)).toList();
        return !screen.screen().truncated() && !screen.screen().hasPasswordField()
            && screen.submissionTargets().isEmpty()
            && screen.items().stream().allMatch(item -> item.kind() == ItemKind.LINK)
            && values.stream().anyMatch(value -> value.length() > 1)
            && values.stream().allMatch(text::contains);
    }

    // 앱이 화면 글을 만드는 방식과 같게 맞춤. 공백은 하나로 줄이고 [1]은 (1)로 적음
    private static String normalize(String text) {
        return text.replaceAll("\\s+", " ").strip().replaceAll("\\[(\\d+)]", "($1)");
    }
}
