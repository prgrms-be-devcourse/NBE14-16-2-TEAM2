package com.hedge.browser.permission;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;

// save를 노출하지 않으려고 JpaRepository를 쓰지 않음
interface SitePermissionRepository extends Repository<SitePermission, Long> {

    record SiteRow(String siteOrigin, SitePermissionStatus status) {
    }

    List<SitePermission> findByUserIdAndStatusOrderByAllowedAtDescIdDesc(long userId, SitePermissionStatus status);

    boolean existsByUserIdAndSiteOriginAndStatus(long userId, String siteOrigin, SitePermissionStatus status);

    @Query("""
        SELECT new com.hedge.browser.permission.SitePermissionRepository$SiteRow(s.siteOrigin, s.status)
        FROM SitePermission s WHERE s.id = :id AND s.userId = :userId
        """)
    Optional<SiteRow> findRow(long id, long userId);

    // 엔티티로 읽으면 이미 불러온 예전 상태를 볼 수 있어 ID만 읽음
    @Query(nativeQuery = true, value = """
        SELECT id FROM site_permissions
        WHERE user_id = :userId AND site_origin = :siteOrigin AND status = 'ALLOWED' FOR SHARE
        """)
    Optional<Long> findAllowedIdForShare(long userId, String siteOrigin);

    // 상태와 상관없이 기록이 있는지. 잠그지 않음
    @Query("SELECT s.id FROM SitePermission s WHERE s.userId = :userId AND s.siteOrigin = :siteOrigin")
    Optional<Long> findId(long userId, String siteOrigin);

    @Query(nativeQuery = true, value = "SELECT id FROM site_permissions WHERE id = :id FOR UPDATE")
    Optional<Long> lock(long id);

    @Query(nativeQuery = true, value = "SELECT id FROM users WHERE id = :userId FOR UPDATE")
    Optional<Long> lockUser(long userId);

    // 이미 허용한 사이트면 시각을 유지. MySQL은 왼쪽부터 대입하므로 status를 마지막에 바꿔야 함
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
        INSERT INTO site_permissions (user_id, site_origin, status, allowed_at, revoked_at, created_at, updated_at)
        VALUES (:userId, :siteOrigin, 'ALLOWED', :now, NULL, :now, :now) AS new
        ON DUPLICATE KEY UPDATE
            allowed_at = IF(site_permissions.status = 'ALLOWED', site_permissions.allowed_at, new.allowed_at),
            updated_at = IF(site_permissions.status = 'ALLOWED', site_permissions.updated_at, new.updated_at),
            revoked_at = NULL,
            status = 'ALLOWED'
        """)
    void allow(long userId, String siteOrigin, Instant now);

    // 기록이 없을 때만 넣고 1. 해제한 기록이 있어도 그대로 두고 0. 없는 사용자면 넣지 않고 0
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(nativeQuery = true, value = """
        INSERT IGNORE INTO site_permissions (user_id, site_origin, status, allowed_at, revoked_at, created_at, updated_at)
        SELECT id, :siteOrigin, 'ALLOWED', :now, NULL, :now, :now FROM users WHERE id = :userId
        """)
    int insertIfAbsent(long userId, String siteOrigin, Instant now);

    // 허용 상태였을 때만 1. 이 순간부터 커밋까지 findAllowedIdForShare가 기다림
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        UPDATE SitePermission s SET s.status = REVOKED, s.revokedAt = :now, s.updatedAt = :now
        WHERE s.id = :id AND s.status = ALLOWED
        """)
    int revoke(long id, Instant now);
}
