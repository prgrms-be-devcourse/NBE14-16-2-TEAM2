package com.hedge.task.approval;

import com.hedge.agent.tool.AskCall;
import java.util.List;

/**
 * PLAN 메시지의 payload. snapshot만 서버 내부용이고 나머지는 앱에 보여 주는 항목.
 *
 * @param fields 보낼 값 전부
 * @param target 화면에 표시된 제출 대상
 */
public record PlanCard(
    int planVersion, String siteOrigin, String targetUrl, String title, List<AskCall.Field> fields, String reason,
    String target, PlanSnapshot snapshot
) {

    static PlanCard of(int planVersion, PlanSnapshot snapshot, String title, List<AskCall.Field> fields, String reason) {
        return new PlanCard(
            planVersion, snapshot.siteOrigin(), snapshot.targetUrl(), title, fields, reason, snapshot.contextLabel(),
            snapshot);
    }
}
