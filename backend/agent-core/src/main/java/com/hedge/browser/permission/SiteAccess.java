package com.hedge.browser.permission;

/**
 * 폰의 브라우저로 주소를 열어도 되는지.
 *
 * @param siteOrigin 명령과 제안에 넣을 사이트. 해석할 수 없는 주소면 null
 * @param card       NEEDS_PERMISSION일 때 사용자에게 보낼 카드. 나머지는 null
 */
public record SiteAccess(Decision decision, String siteOrigin, SitePermissionCard card) {

    // BLOCKED는 사용자에게 묻지도 않음. 도구 결과는 SITE_NOT_ALLOWED
    public enum Decision { ALLOWED, NEEDS_PERMISSION, BLOCKED }
}
