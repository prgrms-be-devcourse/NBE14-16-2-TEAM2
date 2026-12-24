package com.hedge.device;

import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface DeviceRepository extends JpaRepository<Device, Long> {

    Optional<Device> findByUserIdAndInstallId(Long userId, String installId);

    Optional<Device> findByIdAndUserId(Long id, Long userId);

    Optional<Device> findByPushToken(String pushToken);

    // 같은 등록이 동시에 와도 한 행만 생김. 이미 있으면 아무것도 바꾸지 않음
    @Modifying
    @Query(nativeQuery = true, value = """
        INSERT INTO devices (user_id, install_id, created_at, updated_at)
        VALUES (:userId, :installId, :now, :now)
        ON DUPLICATE KEY UPDATE id = id
        """)
    void insertIfAbsent(Long userId, String installId, Instant now);
}
