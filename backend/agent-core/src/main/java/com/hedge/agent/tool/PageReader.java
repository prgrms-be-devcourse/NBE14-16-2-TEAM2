package com.hedge.agent.tool;

// 서버에서 공개 페이지 읽기. C가 com.hedge.web에서 구현
public interface PageReader {

    // 예외를 던지지 않고 실패도 결과로 돌려줌. 내부 주소는 SITE_NOT_ALLOWED, 읽지 못하면 PAGE_LOAD_FAILED
    ToolResult read(String url);
}
