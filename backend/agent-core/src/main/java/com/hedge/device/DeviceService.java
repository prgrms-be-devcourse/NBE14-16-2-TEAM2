package com.hedge.device;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
@RequiredArgsConstructor
public class DeviceService {

    private final DeviceRepository deviceRepository;
    private final TransactionTemplate transactionTemplate;

    // 같은 사용자가 같은 installId로 다시 등록하면 푸시 토큰만 바뀌고 ID는 그대로. pushToken이 null이면 저장된 토큰을 지움
    public Long register(Long userId, UUID installId, String pushToken) {
        try {
            return transactionTemplate.execute(status -> save(userId, installId, pushToken));
        } catch (DataIntegrityViolationException e) {
            // 다른 기기가 같은 푸시 토큰을 동시에 등록한 경우. 다시 하면 그 기기가 보여서 토큰을 옮겨 올 수 있음
            return transactionTemplate.execute(status -> save(userId, installId, pushToken));
        }
    }

    // 로그아웃할 때 사용. 기기는 남기고 푸시 토큰만 지움. 이미 지워졌어도 성공
    @Transactional
    public void removePushToken(Long userId, Long deviceId) {
        deviceRepository.findByIdAndUserId(deviceId, userId)
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND))
            .changePushToken(null);
    }

    private Long save(Long userId, UUID installId, String pushToken) {
        // 조회보다 먼저 실행. 조회를 먼저 하면 동시에 들어온 다른 등록이 만든 행을 볼 수 없음
        deviceRepository.insertIfAbsent(userId, installId.toString(), Instant.now());
        Device device = deviceRepository.findByUserIdAndInstallId(userId, installId.toString()).orElseThrow();
        if (pushToken != null) {
            releaseFromOtherDevice(pushToken, device);
        }
        device.changePushToken(pushToken);
        return device.getId();
    }

    // 폰 하나를 다른 계정으로 쓰거나 앱을 다시 설치한 경우. 지우지 않으면 이전 사용자의 알림이 이 폰에 뜸
    private void releaseFromOtherDevice(String pushToken, Device device) {
        deviceRepository.findByPushToken(pushToken)
            .filter(other -> !other.getId().equals(device.getId()))
            .ifPresent(other -> {
                other.changePushToken(null);
                deviceRepository.flush(); // 새 기기에 저장하기 전에 먼저 비움. push_token은 겹칠 수 없음
            });
    }
}
