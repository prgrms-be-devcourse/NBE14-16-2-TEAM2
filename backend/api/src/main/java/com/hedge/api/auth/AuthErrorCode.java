package com.hedge.api.auth;

import com.hedge.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum AuthErrorCode implements ErrorCode {

    EMAIL_ALREADY_EXISTS(409, "AUTH_EMAIL_ALREADY_EXISTS", "이미 가입한 이메일이에요."),
    // 둘 중 무엇이 틀렸는지는 알리지 않음
    INVALID_CREDENTIALS(401, "AUTH_INVALID_CREDENTIALS", "이메일 또는 비밀번호가 올바르지 않아요.");

    private final int status;
    private final String code;
    private final String message;
}
