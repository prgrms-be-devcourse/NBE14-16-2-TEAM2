package com.hedge.agent.tool;

// 웹 검색. 서비스를 바꿀 때 이 구현만 바꿈
public interface WebSearcher {

    // 예외를 던지지 않음. 성공이면 SearchResults, 검색할 수 없으면 SEARCH_UNAVAILABLE
    ToolResult search(String query);
}
