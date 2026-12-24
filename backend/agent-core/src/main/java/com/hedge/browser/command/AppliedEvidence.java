package com.hedge.browser.command;

import com.hedge.agent.tool.AskCall;
import com.hedge.browser.command.CommandResult.ItemKind;
import java.util.List;
import java.util.Set;

/**
 * 제출한 뒤 다시 읽은 화면이 반영됐다는 근거가 되는지. 근거가 부족하면 성공으로 단정하지 않음.
 *
 * <p>어떤 화면을 완료로 볼지는 계약에 아직 없어, 연습용 사이트처럼 제출한 내용을 그대로 보여 주는 화면만 인정함.
 * 입력을 한 번 더 확인하는 화면은 버튼이 남아 있어 완료로 보지 않음.
 */
final class AppliedEvidence {

    private static final Set<String> CHECKBOX_VALUES = Set.of("선택함", "선택 안 함"); // 화면마다 다르게 표시함

    private AppliedEvidence() {
    }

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
