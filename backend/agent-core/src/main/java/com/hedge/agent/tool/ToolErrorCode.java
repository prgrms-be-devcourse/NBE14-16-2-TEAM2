package com.hedge.agent.tool;

// 도구가 실패한 이유. 앞의 여덟 개는 브라우저 명령 결과의 errorCode와 같은 이름
public enum ToolErrorCode {

    // 화면을 다시 읽고 번호를 다시 고름
    ELEMENT_NOT_FOUND,
    // 주소, 항목 구성, 제출 대상이 달라짐. 화면을 다시 읽고 새 PLAN으로 다시 승인받음
    SCREEN_CHANGED,
    // 제출하지 않았음. 새 PLAN으로 다시 승인받음
    VALUE_MISMATCH,
    // 사용자가 허용하지 않았거나 접속하면 안 되는 주소. 다시 열지 않음
    SITE_NOT_ALLOWED,
    // 승인 없이 쓰기를 골랐음. PLAN으로 승인받음
    NOT_APPROVED,
    // 한 번 더 열어 보고 안 되면 사용자에게 알림
    PAGE_LOAD_FAILED,
    // 반영됐는지 모름. 다시 실행하지 않고 화면을 먼저 읽음
    RESULT_UNKNOWN,
    // 기한이 지나 실행하지 않았음. 쓰기였으면 새 PLAN으로 다시 승인받음
    COMMAND_EXPIRED,

    // 모델이 규격에 맞지 않는 입력을 보냄
    INVALID_INPUT,
    // 검색 서비스가 없거나 응답하지 않음. 사용자에게 주소를 물어봄
    SEARCH_UNAVAILABLE
}
