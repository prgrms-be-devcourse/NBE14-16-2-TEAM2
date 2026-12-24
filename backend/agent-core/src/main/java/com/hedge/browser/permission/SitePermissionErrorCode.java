package com.hedge.browser.permission;

import com.hedge.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum SitePermissionErrorCode implements ErrorCode {

    EXECUTION_IN_PROGRESS(409, "EXECUTION_IN_PROGRESS", "이 사이트에서 진행 중인 일이 있어요. 끝난 뒤에 다시 시도해 주세요.");

    private final int status;
    private final String code;
    private final String message;
}
