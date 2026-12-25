package com.hedge.browser.permission;

import java.util.List;
import java.util.Set;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

// 사용자의 허용보다 우선하는 서버의 차단 규칙
@Component
class SitePolicy {

    static final String LOCAL_PROFILE = "local";

    private static final List<String> INTERNAL_SUFFIXES = List.of("localhost", "local", "internal", "home.arpa");

    private final List<String> blockedHosts;
    private final Set<String> practiceOrigins;

    SitePolicy(SitePolicyProperties properties, Environment environment) {
        this.blockedHosts = properties.blockedHosts();
        // 다른 프로필에서는 설정에 적혀 있어도 예외를 두지 않음
        this.practiceOrigins = environment.acceptsProfiles(Profiles.of(LOCAL_PROFILE))
            ? Set.copyOf(properties.practiceOrigins()) : Set.of();
    }

    // local 프로필에서 설정에 적은 연습용 사이트인지
    boolean isPractice(String siteOrigin) {
        return practiceOrigins.contains(siteOrigin);
    }

    boolean isBlocked(SiteOrigin site) {
        String host = site.host();
        if (blockedHosts.stream().anyMatch(blocked -> isSameOrSubdomain(host, blocked))) {
            return true;
        }
        // 연습용 사이트는 scheme, host, 포트가 모두 같은 주소만 http와 IP 주소를 허용
        if (practiceOrigins.contains(site.value())) {
            return false;
        }
        return !site.scheme().equals("https")
            || site.isIpAddress()
            || !host.contains(".") // 공유기나 사내망에서만 통하는 이름
            || INTERNAL_SUFFIXES.stream().anyMatch(suffix -> isSameOrSubdomain(host, suffix));
    }

    // 점까지 비교. notbank.com은 bank.com의 하위 도메인이 아님
    private static boolean isSameOrSubdomain(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }
}
