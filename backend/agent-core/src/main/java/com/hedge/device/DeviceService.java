package com.hedge.device;

import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class DeviceService {

    private final DeviceRepository deviceRepository;

    // 같은 사용자가 같은 installId로 다시 등록하면 푸시 토큰만 바뀌고 ID는 그대로
    @Transactional
    public Long register(Long userId, UUID installId, String pushToken) {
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
