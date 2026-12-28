package com.hedge.task.approval;

// 거절을 저장하는 통로. 구현은 com.hedge.task의 ApprovalRejectionAdapter. 작업 행을 잠근 트랜잭션에서만 호출됨
public interface ApprovalRejection {

    /**
     * 제안은 PENDING → CANCELED, 작업은 AWAITING_APPROVAL → REJECTED. 끝난 작업이므로 큐에 등록하지 않음.
     * 정해진 폰이 없으면 이 폰으로 정함. 바꿀 수 없으면 예외를 던져 전체를 취소.
     *
     * @param reason 사용자가 적은 거절 이유. 없으면 null
     */
    void reject(long taskId, long planId, long deviceId, String reason);
}
