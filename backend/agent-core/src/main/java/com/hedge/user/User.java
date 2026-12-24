package com.hedge.user;

import com.hedge.common.entity.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;
import java.time.LocalTime;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

// 알림 설정의 처음 값은 users 테이블의 기본값과 같음
@Entity
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User extends BaseEntity {

    @Column(nullable = false)
    private String email;

    @Column(nullable = false)
    private String passwordHash;

    @Column(nullable = false)
    private boolean briefingEnabled = true;

    // 한국 시간. LOCAL_TIME이 아니면 Hibernate가 DB 시간대(UTC)로 바꿔 저장함
    @JdbcTypeCode(SqlTypes.LOCAL_TIME)
    @Column(nullable = false)
    private LocalTime briefingTime = LocalTime.of(8, 0);

    @Column(nullable = false)
    private boolean suggestionEnabled = true;

    public User(String email, String passwordHash) {
        this.email = email;
        this.passwordHash = passwordHash;
    }

    public void changeSettings(boolean briefingEnabled, LocalTime briefingTime, boolean suggestionEnabled) {
        this.briefingEnabled = briefingEnabled;
        this.briefingTime = briefingTime;
        this.suggestionEnabled = suggestionEnabled;
    }
}
