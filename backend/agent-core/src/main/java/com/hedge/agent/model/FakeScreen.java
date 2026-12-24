package com.hedge.agent.model;

import com.hedge.agent.tool.Page;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 가짜 모델이 화면 글에서 칸과 제출 버튼을 찾는 방법. 형식은 앱의 화면 스크립트(HEDGEV2-24)와 같음
record FakeScreen(Page page, List<Input> inputs, Optional<Submit> submit) {

    private static final Pattern INPUT = Pattern.compile(
        "\\[(\\d+)] (.+?) (?:입력칸|선택): (.*?)(?: \\(고를 수 있는 값: (.*)\\))?( \\(바꿀 수 없음\\))?(?: \\(필수\\))?");
    private static final Pattern SUBMIT = Pattern.compile("\\[(\\d+)] (.+) 버튼 \\(제출 대상: (.*)\\)");

    private static final String EMPTY = "비어 있음";
    private static final String NO_NAME = "이름 없음";

    // value는 화면에 지금 들어 있는 값. 비어 있으면 빈 문자열
    record Input(int elementNo, String label, String value, List<String> options, boolean readOnly) {
    }

    record Submit(int elementNo, String label, String target) {
    }

    static FakeScreen of(Page page) {
        List<Input> inputs = new ArrayList<>();
        Submit submit = null;
        for (String line : page.text().split("\n")) {
            Matcher input = INPUT.matcher(line);
            Matcher button = SUBMIT.matcher(line);
            if (input.matches()) {
                inputs.add(new Input(
                    Integer.parseInt(input.group(1)),
                    input.group(2),
                    input.group(3).equals(EMPTY) ? "" : input.group(3),
                    input.group(4) == null ? List.of() : List.of(input.group(4).split(" \\| ")),
                    input.group(5) != null));
            } else if (button.matches()) {
                submit = new Submit(Integer.parseInt(button.group(1)), button.group(2), button.group(3));
            }
        }
        return new FakeScreen(page, inputs, Optional.ofNullable(submit));
    }

    // 이름만으로는 어느 칸인지 정할 수 없음
    boolean hasUnclearLabel() {
        return inputs.stream().map(Input::label).distinct().count() < inputs.size()
            || inputs.stream().anyMatch(input -> input.label().equals(NO_NAME));
    }
}
