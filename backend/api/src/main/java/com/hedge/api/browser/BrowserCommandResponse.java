package com.hedge.api.browser;

import com.hedge.agent.tool.ActCall;
import com.hedge.browser.command.ClaimedCommand;
import com.hedge.browser.command.CommandType;
import com.hedge.browser.command.SubmissionTarget;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

// 공통 계약 02의 명령. 쓰지 않는 항목도 null로 보냄
public record BrowserCommandResponse(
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
    List<ClaimedCommand.ExpectedValue> expectedValues,
    OffsetDateTime expiresAt,
    SubmissionTarget expectedTarget
) {

    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

    static BrowserCommandResponse from(ClaimedCommand command) {
        return new BrowserCommandResponse(
            command.commandId(), command.taskId(), command.commandNo(), command.type(), command.isWrite(),
            command.planVersion(), command.siteOrigin(), command.url(), command.screenCommandId(), command.elementNo(),
            command.label(), command.value(), command.direction(), command.expectedValues(),
            // 초 아래를 버려 앱이 서버보다 늦게까지 실행하지 않게 함
            command.expiresAt().atZone(KOREA).toOffsetDateTime().truncatedTo(ChronoUnit.SECONDS),
            command.expectedTarget());
    }
}
