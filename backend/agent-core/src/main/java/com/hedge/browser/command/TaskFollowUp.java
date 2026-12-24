package com.hedge.browser.command;

// 끝난 명령을 작업에 알리는 통로(TaskFollowUpAdapter)
interface TaskFollowUp {

    /**
     * 명령이 끝나(DONE, FAILED, CANCELED) 작업을 이어서 진행하도록 큐에 등록. 결과 저장과 같은 트랜잭션에서 호출되고
     * 작업 행은 이미 잠겨 있음. 예외를 던지면 결과 저장도 취소됨.
     *
     * <p>여러 칸을 채우는 INPUT은 다음 칸의 명령을 저장했으면 호출하지 않음. DONE인 INPUT의 payload에 inputs가 둘 이상인데
     * 호출됐으면 화면이나 승인이 바뀌어 중간에 멈춘 것이므로 도구가 성공한 것으로 기록하면 안 됨.
     *
     * <p>reconciliation_required인 CANCELED 작업에도 호출됨. 이때 작업 상태를 되살리면 안 됨.
     */
    void onCommandFinished(long taskId, long commandId);
}
