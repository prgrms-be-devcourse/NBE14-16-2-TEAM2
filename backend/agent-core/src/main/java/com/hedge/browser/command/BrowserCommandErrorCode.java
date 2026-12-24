package com.hedge.browser.command;

import com.hedge.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum BrowserCommandErrorCode implements ErrorCode {

    DEVICE_NOT_REGISTERED(400, "DEVICE_NOT_REGISTERED", "등록되지 않은 기기예요."),
    INVALID_STATE(409, "INVALID_STATE", "아직 가져가지 않은 명령이에요."),
    BROWSER_RESULT_CONFLICT(409, "BROWSER_RESULT_CONFLICT", "이미 다른 결과가 저장된 명령이에요.");

    private final int status;
    private final String code;
    private final String message;
}
