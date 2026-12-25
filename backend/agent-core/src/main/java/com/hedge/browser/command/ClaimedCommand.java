package com.hedge.browser.command;

import com.hedge.agent.tool.ActCall;
import java.time.Instant;
import java.util.List;

// 폰에 전달할 명령. 승인한 값이 들어 있으므로 로그에 남기지 않음
public record ClaimedCommand(
    long commandId,
    long taskId,
    int commandNo,
    CommandType type,
    boolean isWrite,
    Integer planVersion,
    String siteOrigin,
    String url,
    Long screenCommandId,
    Integer elementNo,
    String label,
    String value,
    ActCall.Direction direction,
    List<ExpectedValue> expectedValues,
    Instant expiresAt,
    SubmissionTarget expectedTarget
) {

    public record ExpectedValue(int elementNo, String label, String value) {
    }
}
