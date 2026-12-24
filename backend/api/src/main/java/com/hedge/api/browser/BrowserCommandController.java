package com.hedge.api.browser;

import com.hedge.browser.command.BrowserCommandService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/browser-commands")
@RequiredArgsConstructor
public class BrowserCommandController {

    private static final String DEVICE_ID = "Device-Id";

    private final BrowserCommandService browserCommandService;

    // 앱이 열려 있고 작업이 진행 중이면 1초마다 호출. 실행할 명령이 없으면 204
    @PostMapping("/claim")
    public ResponseEntity<BrowserCommandResponse> claim(
        @AuthenticationPrincipal Long userId, @RequestHeader(DEVICE_ID) Long deviceId
    ) {
        return browserCommandService.claim(userId, deviceId)
            .map(command -> ResponseEntity.ok(BrowserCommandResponse.from(command)))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/{commandId}/result")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void saveResult(
        @AuthenticationPrincipal Long userId, @RequestHeader(DEVICE_ID) Long deviceId,
        @PathVariable Long commandId, @Valid @RequestBody BrowserCommandResultRequest request
    ) {
        browserCommandService.saveResult(userId, deviceId, commandId, request.toResult());
    }
}
