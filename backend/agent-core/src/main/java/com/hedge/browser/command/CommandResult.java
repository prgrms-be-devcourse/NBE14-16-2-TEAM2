package com.hedge.browser.command;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.hedge.agent.tool.Page;
import com.hedge.browser.permission.SiteOrigin;
import java.util.List;
import java.util.Optional;

/**
 * 폰이 보낸 실행 결과. screen은 에이전트의 Page 그대로이고, 제출 대상과 항목은 모델에 보내지 않도록 따로 둠.
 *
 * @param screen DONE이면 필수. FAILED는 안전한 화면을 읽지 못했으면 null
 * @param items  화면 글에 번호가 적힌 항목. 화면 글을 해석해 채우지 않음
 */
public record CommandResult(
    Status status, ResultErrorCode errorCode, Page screen, List<ScreenTarget> submissionTargets, List<ScreenItem> items
) {

    private static final String NO_NAME = "이름 없음"; // 이름을 알 수 없는 항목에 앱이 적는 글

    public enum Status { DONE, FAILED }

    // 화면에 있는 제출 버튼 하나와 그 대상
    public record ScreenTarget(int elementNo, SubmissionTarget target) {
    }

    public record ScreenItem(int elementNo, ItemKind kind, String label) {
    }

    // 이동만 하는 것이 분명하지 않은 링크는 앱이 버튼으로 보냄
    public enum ItemKind {
        @JsonProperty("링크") LINK("링크"),
        @JsonProperty("버튼") BUTTON("버튼"),
        @JsonProperty("입력칸") TEXT("입력칸"),
        @JsonProperty("선택") CHOICE("선택");

        private final String text; // 화면 글과 계약에 적는 글자

        ItemKind(String text) {
            this.text = text;
        }

        String text() {
            return text;
        }
    }

    // 값과 번호를 뺀 칸의 모양
    record Field(ItemKind kind, String label) {
    }

    public CommandResult {
        submissionTargets = submissionTargets == null ? List.of() : List.copyOf(submissionTargets);
        items = items == null ? List.of() : List.copyOf(items);
    }

    // 화면에 나온 순서
    List<Field> fields() {
        return items.stream().filter(CommandResult::isField).map(item -> new Field(item.kind(), item.label())).toList();
    }

    // 이름만으로 칸 하나를 고를 수 없으면 빈 값
    Optional<Integer> findFieldNo(String label) {
        return NO_NAME.equals(label) ? Optional.empty() : only(items.stream()
            .filter(item -> isField(item) && item.label().equals(label)).map(ScreenItem::elementNo).toList());
    }

    Optional<ScreenItem> findItem(int elementNo) {
        return only(items.stream().filter(item -> item.elementNo() == elementNo).toList());
    }

    Optional<SubmissionTarget> findTarget(int elementNo) {
        return only(submissionTargets.stream()
            .filter(target -> target.elementNo() == elementNo).map(ScreenTarget::target).toList());
    }

    // 주소의 경로와 화면 글, 항목 이름을 지우고 사이트만 남김
    CommandResult withoutScreenContent() {
        if (screen == null) {
            return this;
        }
        return new CommandResult(status, errorCode,
            new Page(SiteOrigin.of(screen.url()), null, null, false, false), List.of(), List.of());
    }

    private static boolean isField(ScreenItem item) {
        return item.kind() == ItemKind.TEXT || item.kind() == ItemKind.CHOICE;
    }

    private static <T> Optional<T> only(List<T> found) {
        return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
    }
}
