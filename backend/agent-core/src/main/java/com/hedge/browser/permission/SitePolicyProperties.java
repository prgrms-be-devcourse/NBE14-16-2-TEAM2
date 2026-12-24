package com.hedge.browser.permission;

import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * hedge-site-policy.properties. 설정이 없거나 잘못되면 차단이 빠진 채로 실행되지 않게 시작을 중단.
 *
 * @param blockedHosts    사용자가 허용해도 열 수 없는 도메인
 * @param practiceOrigins local 프로필에서만 쓰는 연습용 사이트. 없으면 빈 목록
 */
@ConfigurationProperties("hedge.site-policy")
record SitePolicyProperties(List<String> blockedHosts, List<String> practiceOrigins) {

    SitePolicyProperties {
        if (blockedHosts == null) {
            throw new IllegalArgumentException("hedge.site-policy.blocked-hosts is missing");
        }
        blockedHosts = List.copyOf(blockedHosts);
        for (String host : blockedHosts) {
            if (!SiteOrigin.isHost(host)) {
                throw new IllegalArgumentException("Invalid hedge.site-policy.blocked-hosts: " + host);
            }
        }
        practiceOrigins = practiceOrigins == null ? List.of() : List.copyOf(practiceOrigins);
        for (String origin : practiceOrigins) {
            // 저장하고 비교하는 글자와 같아야 함. 경로가 붙거나 표기가 다르면 어느 주소를 허용하는지 애매함
            if (SiteOrigin.parse(origin).filter(site -> site.value().equals(origin)).isEmpty()) {
                throw new IllegalArgumentException("Invalid hedge.site-policy.practice-origins: " + origin);
            }
        }
    }
}
