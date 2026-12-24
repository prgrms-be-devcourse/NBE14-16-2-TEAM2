package com.hedge.agent.tool;

// 글로 읽기. url이 있으면 서버가 공개 페이지를 읽고, 없으면 폰의 지금 화면을 다시 읽음
public record ReadCall(String url) implements ToolCall {

    public ReadCall {
        ToolCall.require(url == null || !url.isBlank(), "url은 비워 둘 수 없습니다. 지금 화면을 읽으려면 빼세요.");
    }

    public boolean onPhone() {
        return url == null;
    }
}
