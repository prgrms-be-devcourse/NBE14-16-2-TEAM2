package com.hedge.agent.tool;

// 글로 읽기. url이 있으면 서버가 공개 페이지를 읽고, 없으면 폰의 지금 화면을 다시 읽음
public record ReadCall(String url) implements ToolCall {

    public ReadCall {
        url = ToolCall.blankToNull(url);
    }

    public boolean onPhone() {
        return url == null;
    }
}
