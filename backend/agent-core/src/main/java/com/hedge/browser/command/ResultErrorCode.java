package com.hedge.browser.command;

import com.hedge.agent.tool.ToolErrorCode;

// 명령을 실행하지 못한 이유. 공통 계약 02의 errorCode 전부
// 에이전트의 ToolErrorCode 앞 여덟 개와 이름이 같아 그대로 바꿔 전달함. 검색처럼 폰과 상관없는 값은 받지 않으려고 따로 둠
public enum ResultErrorCode {
    ELEMENT_NOT_FOUND,
    SCREEN_CHANGED,
    VALUE_MISMATCH,
    SITE_NOT_ALLOWED,
    NOT_APPROVED,
    COMMAND_EXPIRED, // 기한이 지나 시작하지 않음. 시작한 쓰기의 결과를 모르면 RESULT_UNKNOWN
    PAGE_LOAD_FAILED,
    RESULT_UNKNOWN;

    ToolErrorCode toToolError() {
        return ToolErrorCode.valueOf(name());
    }
}
