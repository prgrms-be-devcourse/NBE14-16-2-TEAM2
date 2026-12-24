package com.hedge.task.approval;

import com.hedge.task.approval.ApprovalBrowser.Screen;
import java.util.List;

/**
 * 제안할 때 서버가 확인한 제출 대상. PLAN 메시지에 함께 저장하고 바꾸지 않으며, 승인하고 쓸 때마다 비교하는 기준이 됨.
 *
 * @param sitePermissionId 제안할 때 허용돼 있던 site_permissions의 ID
 * @param targetUrl        제안할 때 읽은 화면의 주소
 * @param screenCommandId  submitNo를 고른 화면을 보낸 명령의 ID
 * @param submitNo         제안할 때 화면의 제출 버튼 번호
 * @param form             제안할 때 화면에 있던 칸 전부. 값은 넣지 않음
 */
public record PlanSnapshot(
    long sitePermissionId, String siteOrigin, String targetUrl, long screenCommandId, int submitNo,
    String actionUrl, String method, String contextLabel, List<FormField> form
) {

    public record FormField(String kind, String label) {
    }

    static List<FormField> formOf(Screen screen) {
        return screen.fields().stream().map(item -> new FormField(item.kind(), item.label())).toList();
    }

    // 번호는 화면을 다시 읽으면 바뀔 수 있어 비교하지 않음
    boolean hasSameTarget(ApprovalBrowser.Target target) {
        return actionUrl.equals(target.actionUrl()) && method.equals(target.method())
            && contextLabel.equals(target.contextLabel());
    }
}
