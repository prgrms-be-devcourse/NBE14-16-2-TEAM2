package com.hedge.task.approval;

import java.util.Optional;

// 사이트 권한을 확인하는 통로. 구현은 com.hedge.browser.permission의 ApprovalSiteAdapter
public interface ApprovalSites {

    // 주소의 사이트(scheme://host[:port]). 해석이 애매하면 빈 값
    Optional<String> originOf(String url);

    // 지금 허용된 site_permissions의 ID. 커밋할 때까지 철회가 기다리도록 FOR SHARE로 잠그고 읽어야 함
    Optional<Long> findAllowedId(long userId, String siteOrigin);
}
