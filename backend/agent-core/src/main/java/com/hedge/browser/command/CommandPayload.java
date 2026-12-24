package com.hedge.browser.command;

import com.hedge.agent.tool.ActCall;
import com.hedge.browser.permission.SiteOrigin;
import java.util.List;

/**
 * browser_commands.payload. 승인한 값은 넣지 않고, 전달할 때 승인된 제안에서 꺼냄.
 *
 * @param siteOrigin      명령을 실행해도 되는 사이트
 * @param planVersion     쓰기에만 사용
 * @param url             OPEN에만 사용
 * @param direction       SCROLL에만 사용
 * @param screenCommandId CLICK, INPUT에만 사용. 항목 번호를 고른 화면을 보낸 명령의 ID
 * @param elementNo       CLICK, INPUT에만 사용
 * @param inputs          칸 번호와 승인된 항목 이름의 짝. INPUT은 이 명령이 채울 칸과 그다음에 차례로 채울 칸,
 *                        제출 CLICK은 비교할 칸 전부
 * @param expectedTarget  제출 CLICK에만 사용
 */
public record CommandPayload(
    String siteOrigin,
    Integer planVersion,
    String url,
    ActCall.Direction direction,
    Long screenCommandId,
    Integer elementNo,
    List<ActCall.Input> inputs,
    SubmissionTarget expectedTarget
) {

    private static final int MAX_URL = 2048;

    public CommandPayload {
        inputs = inputs == null ? List.of() : List.copyOf(inputs);
    }

    public static CommandPayload open(String siteOrigin, String url) {
        return new CommandPayload(siteOrigin, null, url, null, null, null, null, null);
    }

    public static CommandPayload read(String siteOrigin) {
        return new CommandPayload(siteOrigin, null, null, null, null, null, null, null);
    }

    public static CommandPayload scroll(String siteOrigin, ActCall.Direction direction) {
        return new CommandPayload(siteOrigin, null, null, direction, null, null, null, null);
    }

    // 단순 이동이 확실한 링크
    public static CommandPayload link(String siteOrigin, long screenCommandId, int elementNo) {
        return new CommandPayload(siteOrigin, null, null, null, screenCommandId, elementNo, null, null);
    }

    // 첫 칸을 채우는 명령. 나머지 칸은 결과를 받은 뒤 새 화면에서 번호를 다시 찾아 발행함
    public static CommandPayload input(
        String siteOrigin, int planVersion, long screenCommandId, List<ActCall.Input> inputs
    ) {
        return new CommandPayload(
            siteOrigin, planVersion, null, null, screenCommandId, inputs.getFirst().elementNo(), inputs, null);
    }

    public static CommandPayload submit(
        String siteOrigin, int planVersion, long screenCommandId, int elementNo,
        List<ActCall.Input> inputs, SubmissionTarget expectedTarget
    ) {
        return new CommandPayload(
            siteOrigin, planVersion, null, null, screenCommandId, elementNo, inputs, expectedTarget);
    }

    // 종류에 맞는 항목만 있는지 확인. 대상을 검증할 수 없는 쓰기(제출이 아닌 CLICK, OPEN, SCROLL)는 규격에 맞지 않음
    boolean isValidFor(CommandType type, boolean write) {
        boolean submit = type == CommandType.CLICK && write;
        boolean onElement = type == CommandType.CLICK || type == CommandType.INPUT;
        return siteOrigin != null && siteOrigin.equals(SiteOrigin.of(siteOrigin))
            && write == (submit || type == CommandType.INPUT)
            && write == (planVersion != null)
            && (type == CommandType.OPEN ? opensOwnSite() : url == null)
            && (type == CommandType.SCROLL) == (direction != null)
            && onElement == (screenCommandId != null)
            && onElement == (elementNo != null)
            && submit == (expectedTarget != null)
            && (type == CommandType.INPUT ? startsWithElement() : submit || inputs.isEmpty());
    }

    private boolean opensOwnSite() {
        return url != null && url.length() <= MAX_URL && siteOrigin.equals(SiteOrigin.of(url));
    }

    private boolean startsWithElement() {
        return !inputs.isEmpty() && inputs.getFirst().elementNo().equals(elementNo);
    }
}
