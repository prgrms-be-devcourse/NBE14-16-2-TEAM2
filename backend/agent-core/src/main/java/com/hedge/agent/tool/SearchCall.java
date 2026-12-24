package com.hedge.agent.tool;

// 웹에서 찾기
public record SearchCall(String query) implements ToolCall {

    public SearchCall {
        ToolCall.require(ToolCall.hasText(query), "query가 필요합니다.");
    }
}
