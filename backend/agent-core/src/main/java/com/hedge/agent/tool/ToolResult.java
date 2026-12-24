package com.hedge.agent.tool;

// 도구 하나의 결과. 성공이면 errorCode가 null. 실패해도 읽은 화면이 있으면 data에 넣음
public record ToolResult(ToolErrorCode errorCode, ToolData data) {

    public static ToolResult success(ToolData data) {
        return new ToolResult(null, data);
    }

    public static ToolResult failure(ToolErrorCode errorCode, ToolData data) {
        return new ToolResult(errorCode, data);
    }

    public boolean succeeded() {
        return errorCode == null;
    }
}
