package com.hedge.api.site;

import com.hedge.browser.permission.SitePermissionService;
import com.hedge.browser.permission.SiteRevocationService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// 허용은 채팅의 사이트 허용 카드에서 하므로 여기에는 없음
@RestController
@RequestMapping("/api/sites")
@RequiredArgsConstructor
public class SiteController {

    private final SitePermissionService sitePermissionService;
    private final SiteRevocationService siteRevocationService;

    @GetMapping
    public SitesResponse getAll(@AuthenticationPrincipal Long userId) {
        return SitesResponse.from(sitePermissionService.findAllowed(userId));
    }

    // 이미 해제한 사이트도 204. 실행 중이거나 결과를 확인하는 작업이 있으면 409
    @DeleteMapping("/{siteId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal Long userId, @PathVariable Long siteId) {
        siteRevocationService.revoke(userId, siteId);
    }
}
