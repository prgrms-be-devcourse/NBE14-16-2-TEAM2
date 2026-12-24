package com.hedge.agent.loop;

import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.ToolCall;

// 루프가 멈춘 이유. 워커가 다음에 할 일 하나
public sealed interface LoopResult {

    // 폰에 보낼 명령으로 저장. call은 ActCall이거나 url이 없는 ReadCall
    // INPUT은 칸마다 명령 하나로 나눠 차례로 보내고, 모두 끝나거나 하나라도 실패하면 루프를 다시 부름
    // 입력할 때마다 번호가 바뀔 수 있음. 다음 칸은 직전 명령이 돌려준 화면에서 항목 이름으로 번호를 다시 확인한 뒤 보냄
    record RunOnPhone(ToolCall call) implements LoopResult {

        public RunOnPhone {
            if (!(call instanceof ActCall || call instanceof ReadCall read && read.onPhone())) {
                throw new IllegalArgumentException("폰에서 실행하는 도구가 아닙니다.");
            }
        }
    }

    // 채팅 카드로 저장. RESULT면 작업을 끝내고, 아니면 사용자의 답을 기다림
    record AskUser(AskCall call) implements LoopResult {
    }

    // 도구 없이 글로 답함. TEXT 메시지를 남기고 작업을 끝냄. 쓰기를 실행한 작업은 반영을 확인하기 전에 끝내지 않음
    record Answered(String content) implements LoopResult {
    }

    // 더 진행할 수 없음. 작업을 실패로 끝냄
    record Stopped(Reason reason) implements LoopResult {

        public enum Reason { MODEL_CALL_LIMIT, MODEL_ERROR }
    }
}
