package com.hedge.task;

// 다른 패키지에 알려 주는 작업의 지금 상태. 잠근 순간의 값이므로 트랜잭션 밖에서는 이미 바뀌었을 수 있음
public record TaskRef(
    long taskId, long userId, Long deviceId, TaskStatus status, Long pendingMessageId, long version,
    boolean reconciliationRequired
) {
}
