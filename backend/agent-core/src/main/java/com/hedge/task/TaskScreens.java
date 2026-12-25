package com.hedge.task;

/**
 * 끝난 작업의 화면을 지우는 통로 (계약 03: 결과 화면은 작업 종료 후 삭제). 구현은 com.hedge.browser.command에 있음.
 *
 * <p>작업을 끝내는 코드는 모두 같은 트랜잭션에서 호출해야 함. 끝난 뒤 도착한 화면은 결과를 저장하는 쪽이 남기지 않음.
 */
public interface TaskScreens {

    // 작업 행을 잠근 채 호출. browser_commands를 잠그므로 planned_actions를 바꾼 뒤, 메시지를 저장(users를 잠금)하기 전이어야 함
    void clear(long taskId);
}
