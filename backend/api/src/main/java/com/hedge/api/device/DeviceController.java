package com.hedge.api.device;

import com.hedge.device.DeviceService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class DeviceController {

    private final DeviceService deviceService;

    // 앱이 로그인한 직후와 푸시 토큰이 바뀌었을 때 호출. pushToken은 항상 현재 값을 보냄. 생략하거나 null이면 지워짐
    @PutMapping("/api/devices")
    public DeviceResponse register(
        @AuthenticationPrincipal Long userId, @Valid @RequestBody DeviceRequest request
    ) {
        return new DeviceResponse(deviceService.register(userId, request.installId(), request.pushToken()));
    }

    // 앱이 로그아웃할 때 호출
    @DeleteMapping("/api/devices/{deviceId}/push-token")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removePushToken(@AuthenticationPrincipal Long userId, @PathVariable Long deviceId) {
        deviceService.removePushToken(userId, deviceId);
    }

    public record DeviceRequest(
        @NotNull(message = "필수예요.") UUID installId,
        @Size(min = 1, max = 255, message = "1자 이상 255자 이하여야 해요.") String pushToken
    ) {
    }

    public record DeviceResponse(Long deviceId) {
    }
}
