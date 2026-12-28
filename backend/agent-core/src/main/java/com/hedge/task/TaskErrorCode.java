package com.hedge.task;

import com.hedge.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum TaskErrorCode implements ErrorCode {

    DEVICE_NOT_REGISTERED(400, "DEVICE_NOT_REGISTERED", "등록되지 않은 기기예요."),
    // 답하려는 카드가 지금 기다리는 카드가 아님
    QUESTION_OUTDATED(409, "QUESTION_OUTDATED", "이미 지나간 질문이에요. 새 질문을 확인해 주세요."),
    // details.currentStatus 포함. 기한이 지났으면 details.reason이 EXPIRED
    INVALID_STATE(409, "INVALID_STATE", "지금은 답할 수 없는 작업이에요.");

    private final int status;
    private final String code;
    private final String message;
}
