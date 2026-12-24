package com.hedge.agent.loop;

import java.util.List;

/**
 * 루프를 시작하거나 이어 갈 때 필요한 것. 워커가 DB에서 채움.
 *
 * <p>서버에서 끝난 search와 read(url)의 결과는 저장할 곳이 아직 없어 history에 들어 있지 않음.
 * 루프를 다시 부르면 사라지므로, 두 도구를 연결하기 전(HEDGEV2-35, 45)에 저장 방법을 B와 정해야 함.
 *
 * @param request 사용자의 첫 요청
 * @param history 지금까지 폰과 채팅에서 끝난 도구 호출. 오래된 것부터. 처음이면 비어 있음
 */
public record LoopInput(long taskId, String request, List<ToolStep> history) {

    public LoopInput {
        history = List.copyOf(history);
    }
}
