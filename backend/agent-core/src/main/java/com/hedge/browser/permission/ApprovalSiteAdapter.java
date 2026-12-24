package com.hedge.browser.permission;

import com.hedge.task.approval.ApprovalSites;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 승인 서비스가 사이트 허용을 확인하는 통로
@Component
@RequiredArgsConstructor
class ApprovalSiteAdapter implements ApprovalSites {

    private final SitePermissionService sitePermissionService;

    @Override
    public Optional<String> originOf(String url) {
        return SiteOrigin.parse(url).map(SiteOrigin::value);
    }

    @Override
    public Optional<Long> findAllowedId(long userId, String siteOrigin) {
        return sitePermissionService.findAllowedId(userId, siteOrigin);
    }
}
