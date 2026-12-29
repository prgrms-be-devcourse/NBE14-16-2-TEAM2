package com.hedge.browser.permission;

import com.hedge.browser.permission.SiteAccess.Decision;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Predicate;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@RequiredArgsConstructor
public class SitePermissionService {

    private final SitePermissionRepository permissionRepository;
    private final SitePolicy sitePolicy;

    // 열기 전에 카드가 필요한지 확인. 잠그지 않으므로 명령을 만들 때는 checkForShare를 사용
    @Transactional(readOnly = true)
    public SiteAccess check(long userId, String url) {
        return check(url, origin -> permissionRepository.existsByUserIdAndSiteOriginAndStatus(
            userId, origin, SitePermissionStatus.ALLOWED));
    }

    // 주소를 여는 명령을 만드는 트랜잭션에서 호출. ALLOWED면 findAllowedId처럼 커밋할 때까지 해제가 기다림
    @Transactional(propagation = Propagation.MANDATORY)
    public SiteAccess checkForShare(long userId, String url) {
        return check(url, origin -> permissionRepository.findAllowedIdForShare(userId, origin).isPresent());
    }

    private SiteAccess check(String url, Predicate<String> allowed) {
        SiteOrigin site = SiteOrigin.parse(url).orElse(null);
        if (site == null || sitePolicy.isBlocked(site)) {
            return new SiteAccess(Decision.BLOCKED, site == null ? null : site.value(), null);
        }
        return allowed.test(site.value())
            ? new SiteAccess(Decision.ALLOWED, site.value(), null)
            : new SiteAccess(Decision.NEEDS_PERMISSION, site.value(), SitePermissionCard.of(site));
    }

    // 명령이나 제안을 저장, 승인, 전달하는 트랜잭션에서 호출. 권한 행을 FOR SHARE로 잠가 커밋할 때까지 해제가 기다리게 함
    // 허용하지 않았거나 해제했거나 차단한 사이트면 비어 있음. 허용한 뒤 금지 목록에 추가된 사이트도 막음
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Long> findAllowedId(long userId, String siteOrigin) {
        return usable(siteOrigin).flatMap(site -> permissionRepository.findAllowedIdForShare(userId, site.value()));
    }

    // 카드에서 ALLOW를 고른 답을 저장하는 트랜잭션에서 호출. siteOrigin은 앱의 요청이 아니라 저장된 카드에서 꺼냄
    // 카드를 보낸 뒤 차단된 사이트면 저장하지 않고 false. DENY는 저장할 것이 없어 메서드가 없음
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean allow(long userId, String siteOrigin) {
        Optional<SiteOrigin> site = usable(siteOrigin);
        site.ifPresent(value -> allowUsable(userId, value.value()));
        return site.isPresent();
    }

    // 잠금 순서는 다른 요청과 같이 권한 행 → 사용자 행. 권한 행은 UNIQUE → PRIMARY
    private void allowUsable(long userId, String siteOrigin) {
        // 없는 행을 잠그면 REPEATABLE_READ에서 틈이 잠겨 동시에 처음 허용할 때 교착되므로 있을 때만 잠금
        Optional<Long> locked = permissionRepository.findId(userId, siteOrigin)
            .flatMap(id -> permissionRepository.lock(userId, siteOrigin));
        if (locked.isPresent()) {
            permissionRepository.allowAgain(locked.get(), Instant.now());
            return;
        }
        // 새 행을 넣으면 외래 키 때문에 사용자 행에 공유 잠금이 걸림. 그 뒤에 메시지를 저장하며 배타 잠금으로 바꾸면
        // 동시 요청끼리 교착되므로 먼저 잠금. 잠근 동안에는 다른 요청이 이 사용자의 새 행을 넣지 못함
        permissionRepository.lockUser(userId);
        // 기다리는 동안 다른 요청이 넣었을 수 있음. 사용자 행을 잠근 채 그 행을 기다리면 순서가 뒤집히므로 잠그지 않고 읽음
        SitePermissionStatus latest = findLatestStatus(userId, siteOrigin).orElse(null);
        if (latest == null) {
            permissionRepository.allow(userId, siteOrigin, Instant.now());
        } else if (latest == SitePermissionStatus.REVOKED) {
            // 허용하는 도중에 해제까지 끝남. 되살리지 않고 모두 취소. 작업을 잠근 카드 답변은 해제가 그 작업을 기다려 여기에 오지 않음
            throw new ConcurrencyFailureException("Site permission was revoked while it was being allowed");
        }
    }

    // READ_COMMITTED가 아니면 다시 조회해도 트랜잭션이 처음 읽은 시점의 내용을 보므로 새 트랜잭션으로 읽음
    private Optional<SitePermissionStatus> findLatestStatus(long userId, String siteOrigin) {
        Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
        return Objects.equals(isolation, TransactionDefinition.ISOLATION_READ_COMMITTED)
            ? permissionRepository.findStatus(userId, siteOrigin)
            : permissionRepository.findCommittedStatus(userId, siteOrigin);
    }

    // 성공 화면을 알고 있는 연습용 사이트(practice/)인지. local 프로필이 아니면 항상 false
    public boolean isPracticeSite(String siteOrigin) {
        return siteOrigin != null && sitePolicy.isPractice(siteOrigin);
    }

    // 최근에 허용한 순서
    @Transactional(readOnly = true)
    public List<SitePermission> findAllowed(long userId) {
        return permissionRepository.findByUserIdAndStatusOrderByAllowedAtDescIdDesc(
            userId, SitePermissionStatus.ALLOWED);
    }

    // 이미 정규화된 origin만 받음. 전체 주소나 표기가 다른 origin이 넘어오면 호출한 쪽의 실수이므로 거절
    private Optional<SiteOrigin> usable(String siteOrigin) {
        return SiteOrigin.parse(siteOrigin)
            .filter(site -> site.value().equals(siteOrigin) && !sitePolicy.isBlocked(site));
    }
}
