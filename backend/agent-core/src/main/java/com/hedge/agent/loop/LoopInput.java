package com.hedge.agent.loop;

import java.util.List;

/**
 * 루프를 시작하거나 이어 갈 때 필요한 것. 워커가 DB에서 채움.
 *
 * @param request 사용자의 첫 요청
 * @param history 지금까지 폰과 채팅에서 끝난 도구 호출. 오래된 것부터. 처음이면 비어 있음
 */
public record LoopInput(long taskId, String request, List<ToolStep> history) {

    public LoopInput {
        history = List.copyOf(history);
    }
}
