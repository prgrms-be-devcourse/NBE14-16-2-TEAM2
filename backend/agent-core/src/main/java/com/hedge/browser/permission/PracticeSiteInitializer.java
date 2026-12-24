package com.hedge.browser.permission;

import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * local 프로필로 서버를 시작할 때 설정의 연습용 사이트를 임시 사용자에게 허용해 둠 (계약 02, 확인할 안건 Q3).
 *
 * <p>기록이 없는 사이트만 넣음. 사용자가 해제한 사이트는 서버를 다시 시작해도 되살리지 않고, 사용자가 카드에서 다시 허용해야 함.
 */
@Slf4j
@Component
@Profile(SitePolicy.LOCAL_PROFILE)
@RequiredArgsConstructor
class PracticeSiteInitializer {

    // api의 LocalUserInitializer가 만드는 임시 사용자. 다른 사용자에게는 넣지 않음
    static final long LOCAL_USER_ID = 1L;

    private final SitePolicyProperties properties;
    private final SitePolicy sitePolicy;
    private final SitePermissionRepository permissionRepository;

    // 임시 사용자를 만드는 ApplicationRunner가 끝난 뒤에 실행됨
    @EventListener(ApplicationReadyEvent.class)
    void allowPracticeSites() {
        for (String origin : properties.practiceOrigins()) {
            if (sitePolicy.isBlocked(SiteOrigin.parse(origin).orElseThrow())) {
                log.warn("Practice site is in blocked-hosts, not allowed: {}", origin);
                continue;
            }
            int inserted = permissionRepository.insertIfAbsent(LOCAL_USER_ID, origin, Instant.now());
            log.info("Practice site {}: {}", origin, inserted == 1 ? "allowed" : "kept as is");
        }
    }
}
