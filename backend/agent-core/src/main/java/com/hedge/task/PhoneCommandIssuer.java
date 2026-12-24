package com.hedge.task;

import com.hedge.agent.tool.ToolCall;

/**
 * 폰에서 실행할 도구 호출을 명령으로 저장. 구현은 com.hedge.browser.command에 있음.
 *
 * <p>작업 행을 잠근 트랜잭션에서 호출됨. 예외를 던지면 루프의 결과가 모두 취소되고 큐 작업이 다시 실행됨.
 * 명령 대신 카드가 필요하면 {@link TaskStateService#askUser}, 명령 없이 바로 이어 가려면
 * {@link TaskStateService#resume}을 같은 트랜잭션에서 호출.
 */
public interface PhoneCommandIssuer {

    // call은 ActCall이거나 url이 없는 ReadCall. INPUT은 칸마다 명령 하나로 나눠 차례로 발행
    void issue(TaskRef task, ToolCall call);
}
