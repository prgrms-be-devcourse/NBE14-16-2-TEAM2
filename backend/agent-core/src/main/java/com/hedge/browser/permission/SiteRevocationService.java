package com.hedge.browser.permission;

import com.hedge.browser.permission.SitePermissionRepository.SiteRow;
import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SiteRevocationService {

    private final SitePermissionRepository permissionRepository;
    private final ObjectProvider<SiteWorkCanceller> workCanceller;

    /**
     * 사이트 허용을 해제하고 아직 실행하지 않은 제안과 명령을 취소. 하나라도 실패하면 모두 되돌림.
     *
     * <p>이미 해제한 사이트면 아무것도 하지 않음. 없는 기록이거나 다른 사용자의 기록이면 COMMON_NOT_FOUND.
     *
     * <p>다른 트랜잭션 안에서 호출하면 안 됨. 격리 수준이 바깥 것으로 바뀌고 잠금 순서도 지킬 수 없음.
     *
     * @param userId 로그인한 사용자. 요청 본문의 값을 넘기면 안 됨
     * @param siteId site_permissions의 ID
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void revoke(long userId, long siteId) {
        SiteRow site = permissionRepository.findRow(siteId, userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        if (site.status() == SitePermissionStatus.REVOKED) {
            return;
        }
        // 연결된 구현이 없으면 예외. 취소하지 않은 승인은 같은 사이트를 다시 허용할 때 되살아남
        SiteWorkCanceller canceller = workCanceller.getObject();
        canceller.lockTasks(userId, siteId, site.siteOrigin());
        if (permissionRepository.revoke(siteId, Instant.now()) == 0) {
            return; // 기다리는 동안 다른 요청이 해제함
        }
        if (canceller.isExecuting(userId, siteId, site.siteOrigin())) {
            throw new BusinessException(SitePermissionErrorCode.EXECUTION_IN_PROGRESS);
        }
        canceller.cancelPending(userId, siteId, site.siteOrigin());
    }
}
