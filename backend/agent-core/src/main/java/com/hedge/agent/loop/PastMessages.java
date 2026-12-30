package com.hedge.agent.loop;

import java.util.List;
import java.util.Map;

// 이번 작업보다 앞선 같은 사용자의 대화. com.hedge.task의 PastMessageReader가 구현
public interface PastMessages {

    // 오래된 것부터. 이번 작업의 메시지는 들어 있지 않음. 같은 작업을 다시 실행해도 결과가 같음
    List<PastMessage> findBefore(long taskId);

    /**
     * @param from USER 또는 AGENT
     * @param card 제안과 결과 카드의 제목, 주소, 상태. 상태는 결과 카드에만 있음. 다른 메시지면 비어 있음
     */
    record PastMessage(String from, String content, Map<String, Object> card) {
    }
}
