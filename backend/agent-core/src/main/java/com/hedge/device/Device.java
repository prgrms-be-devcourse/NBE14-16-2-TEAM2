package com.hedge.device;

import com.hedge.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 앱을 설치한 폰 하나. 새 행은 DeviceRepository.insertIfAbsent로만 만듦
@Entity
@Table(name = "devices")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Device extends BaseEntity {

    @Column(nullable = false, updatable = false)
    private Long userId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(nullable = false, updatable = false, length = 36)
    private String installId;

    private String pushToken; // 알림을 허용하지 않았으면 null

    void changePushToken(String pushToken) {
        this.pushToken = pushToken;
    }
}
