package com.hedge.task.approval;

import com.hedge.agent.tool.AskCall;
import java.util.List;

// RESULT 메시지의 payload. title을 뺀 모든 항목은 승인한 제안에서 꺼냄
public record ResultCard(
    int planVersion, String siteOrigin, String targetUrl, AskCall.Status status, String title,
    List<AskCall.Field> fields
) {
}
