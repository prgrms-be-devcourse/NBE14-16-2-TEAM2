package com.hedge.task;

import com.hedge.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum TaskErrorCode implements ErrorCode {

    DEVICE_NOT_REGISTERED(400, "DEVICE_NOT_REGISTERED", "등록되지 않은 기기예요.");

    private final int status;
    private final String code;
    private final String message;
}
