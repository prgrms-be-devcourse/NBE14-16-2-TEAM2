package com.hedge.common.error;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum CommonErrorCode implements ErrorCode {

    INVALID_INPUT(400, "COMMON_INVALID_INPUT", "입력값이 올바르지 않아요."),
    UNAUTHORIZED(401, "COMMON_UNAUTHORIZED", "로그인이 필요해요."),
    FORBIDDEN(403, "COMMON_FORBIDDEN", "접근 권한이 없어요."),
    NOT_FOUND(404, "COMMON_NOT_FOUND", "요청한 정보를 찾을 수 없어요."),
    INTERNAL_ERROR(500, "COMMON_INTERNAL_ERROR", "일시적인 오류가 발생했어요. 잠시 후 다시 시도해 주세요.");

    private final int status;
    private final String code;
    private final String message;
}
