package com.hedge.browser.permission;

import com.hedge.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 조회용. 허용과 해제는 동시에 요청해도 안전하도록 SitePermissionRepository의 SQL로만 바꿈
@Getter
@Entity
@Table(name = "site_permissions")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SitePermission extends BaseEntity {

    @Column(nullable = false, updatable = false)
    private Long userId;

    @Column(nullable = false, updatable = false, length = 300)
    private String siteOrigin;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private SitePermissionStatus status;

    @Column(nullable = false)
    private Instant allowedAt; // 마지막으로 허용한 시각

    private Instant revokedAt; // 다시 허용하면 null
}
