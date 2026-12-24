package com.hedge.task.approval;

import java.util.List;
import java.util.Optional;
import java.util.Set;

// 폰의 화면과 쓰기의 결과를 읽는 통로. 구현은 com.hedge.browser.command. 작업 행을 잠근 트랜잭션에서만 호출됨
public interface ApprovalBrowser {

    // 이 작업과 폰에서 가장 최근에 성공한 화면. 화면 글을 지웠거나 늦게 온 결과면 빈 값
    Optional<Screen> findLatestScreen(long taskId, long deviceId);

    // 이미 제출했거나, 보냈지만 반영 여부를 모르는 쓰기가 이 작업에 있는지. 시작하지 않은 것이 확실한 실패는 제외
    boolean mayHaveSubmitted(long taskId);

    // 사이트를 다시 읽어 확인한 결과. 명령이 DONE인 것만으로는 APPLIED가 아님. 근거가 부족하면 UNKNOWN
    Outcome findOutcome(long planId);

    enum Outcome { APPLIED, NOT_APPLIED, UNKNOWN }

    /**
     * 계약 02의 screen에서 확인에 쓰는 항목.
     *
     * @param commandId 화면을 보낸 명령의 ID
     * @param items     화면 글에 번호가 적힌 항목. 보내지 않은 화면이면 빈 배열이고, 그때는 제안과 쓰기를 모두 막음
     */
    record Screen(
        long commandId, String url, boolean truncated, boolean hasPasswordField, List<Target> targets, List<Item> items
    ) {

        private static final Set<String> FIELD_KINDS = Set.of("입력칸", "선택");
        private static final String NO_NAME = "이름 없음";

        public Screen {
            targets = targets == null ? List.of() : List.copyOf(targets);
            items = items == null ? List.of() : List.copyOf(items);
        }

        Optional<Target> findTarget(Integer elementNo) {
            return only(targets.stream().filter(target -> Integer.valueOf(target.elementNo()).equals(elementNo)).toList());
        }

        // 다른 주소로 이동하기만 하는 것이 분명한 항목인지
        boolean isLink(Integer elementNo) {
            return targets.stream().noneMatch(target -> elementNo.equals(target.elementNo()))
                && only(items.stream().filter(item -> elementNo.equals(item.elementNo())).toList())
                    .filter(item -> item.kind().equals("링크")).isPresent();
        }

        // 값을 넣을 수 있는 칸. 화면에 나온 순서
        List<Item> fields() {
            return items.stream().filter(item -> FIELD_KINDS.contains(item.kind())).toList();
        }

        // 이름만으로 칸 하나를 고를 수 없으면 빈 값
        Optional<Item> findField(String label) {
            return NO_NAME.equals(label)
                ? Optional.empty() : only(fields().stream().filter(item -> item.label().equals(label)).toList());
        }

        // 이름이 겹치거나 없어 사용자에게 구분해 보여줄 수 없는 칸이 있는지
        boolean hasAmbiguousField() {
            return fields().stream().anyMatch(item -> findField(item.label()).isEmpty());
        }

        // 값을 붙인 주소로 제출되는 폼이 있을 수 있는지. 이름을 알 수 없는 폼은 targets에 없으므로 남는 버튼도 폼으로 봄
        boolean mayHaveGetForm() {
            return items.isEmpty() || targets.stream().anyMatch(target -> !"POST".equals(target.method()))
                || items.stream().anyMatch(item -> item.kind().equals("버튼") && findTarget(item.elementNo()).isEmpty());
        }

        private static <T> Optional<T> only(List<T> found) {
            return found.size() == 1 ? Optional.of(found.getFirst()) : Optional.empty();
        }
    }

    // submissionTargets의 원소
    record Target(int elementNo, String actionUrl, String method, String contextLabel) {
    }

    // items의 원소. kind는 링크, 버튼, 입력칸, 선택 중 하나
    record Item(int elementNo, String kind, String label) {
    }
}
