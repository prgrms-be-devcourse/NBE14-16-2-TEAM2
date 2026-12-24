package com.hedge.browser.command;

// 사이트 권한을 확인하는 통로(SitePermissionAdapter)
interface SitePermissionCheck {

    // 호출한 트랜잭션에서 권한 행을 FOR SHARE로 잠그고 읽어야 함. 잠그지 않으면 권한 철회와 동시에 전달될 수 있음
    boolean isAllowed(long userId, String siteOrigin);
}
