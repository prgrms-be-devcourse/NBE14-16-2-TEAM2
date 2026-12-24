package com.hedge.browser.permission;

import java.util.List;

// SITE_PERMISSION 메시지의 payload. 모델이 아니라 서버가 만듦
public record SitePermissionCard(String siteOrigin, List<Option> options) {

    public static final String ALLOW = "ALLOW";
    public static final String DENY = "DENY";

    public record Option(String id, String label) {
    }

    static SitePermissionCard of(SiteOrigin site) {
        return new SitePermissionCard(
            site.value(), List.of(new Option(ALLOW, "허용"), new Option(DENY, "허용 안 함")));
    }

    // 메시지의 content. payload에는 계약에 없는 항목을 추가하지 않음
    public String content() {
        return siteOrigin + " 사이트를 열어도 될까요? 이 사이트에서 읽은 글이 햇지 서버와 AI 모델 공급자에 전달됩니다.";
    }
}
