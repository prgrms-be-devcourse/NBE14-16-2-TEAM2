package com.hedge.api.site;

import com.hedge.browser.permission.SitePermission;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

public record SitesResponse(List<Site> sites) {

    private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

    public record Site(Long siteId, String siteOrigin, OffsetDateTime allowedAt) {
    }

    static SitesResponse from(List<SitePermission> permissions) {
        return new SitesResponse(permissions.stream()
            .map(p -> new Site(p.getId(), p.getSiteOrigin(),
                // API의 시각은 한국 시간, 초 단위
                p.getAllowedAt().truncatedTo(ChronoUnit.SECONDS).atZone(KOREA).toOffsetDateTime()))
            .toList());
    }
}
