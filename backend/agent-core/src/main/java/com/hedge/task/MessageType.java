package com.hedge.task;

import java.util.List;

// 채팅 카드의 종류와 앱에 보내는 payload 항목. 여기 없는 항목은 서버 내부용이라 응답에서 빠짐
public enum MessageType {
    TEXT(List.of()),
    QUESTION(List.of("options")),
    SITE_PERMISSION(List.of("siteOrigin", "options")),
    PLAN(List.of("planVersion", "siteOrigin", "targetUrl", "title", "fields", "reason", "target")),
    HANDOFF(List.of("reason", "siteOrigin", "options")),
    RESULT(List.of("planVersion", "siteOrigin", "targetUrl", "status", "title", "fields"));

    private final List<String> publicKeys;

    MessageType(List<String> publicKeys) {
        this.publicKeys = publicKeys;
    }

    List<String> publicKeys() {
        return publicKeys;
    }
}
