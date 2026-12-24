package com.hedge.task;

// 작업에 사건을 반영한 결과. 예외로 알리면 호출한 쪽이 함께 저장하던 내용까지 취소되므로 값으로 돌려줌
public enum EventOutcome {
    // 상태를 바꿈. resume과 answer는 큐에도 등록함
    ACCEPTED,
    // 그 사이 다른 사건이 먼저 반영됐거나 지난 카드에 답함. 아무것도 바꾸지 않음
    STALE,
    // 이미 끝난 작업. 되살리지 않음
    ENDED,
    // 지금 상태에서는 할 수 없음. 답할 기한이 지난 경우도 포함
    NOT_ALLOWED
}
