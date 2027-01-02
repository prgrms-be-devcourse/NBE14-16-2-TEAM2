package com.hedge.agent.loop;

import java.util.List;

/**
 * 루프를 시작하거나 이어 갈 때 필요한 것. 워커가 DB에서 채움.
 *
 * <p>서버에서 끝난 search와 read(url)의 결과는 저장하지 않아 history에 들어 있지 않음.
 * 루프를 다시 부르면 사라지고, 모델이 필요하면 다시 찾거나 읽음. 사이트를 허용받느라 멈춘 주소만 allowedUrl로 이어 감.
 *
 * @param request 사용자의 첫 요청
 * @param history 지금까지 폰과 채팅에서 끝난 도구 호출. 오래된 것부터. 처음이면 비어 있음
 * @param allowedUrl 사용자가 방금 사이트를 허용해 바로 열 주소. 없으면 null
 */
public record LoopInput(long taskId, String request, List<ToolStep> history, String allowedUrl) {

    public LoopInput {
        history = List.copyOf(history);
    }
}
