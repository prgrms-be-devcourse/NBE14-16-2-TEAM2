package com.hedge.browser.command;

import com.hedge.browser.permission.SitePermissionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class SitePermissionAdapter implements SitePermissionCheck {

    private final SitePermissionService sitePermissionService;

    @Override
    public boolean isAllowed(long userId, String siteOrigin) {
        return sitePermissionService.findAllowedId(userId, siteOrigin).isPresent();
    }
}
