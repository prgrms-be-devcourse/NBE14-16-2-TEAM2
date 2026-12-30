package com.hedge.user;

import com.hedge.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum UserErrorCode implements ErrorCode {

    // 사이트 허용 해제와 같은 코드. 앱은 코드로 구분하고 문구만 다름
    EXECUTION_IN_PROGRESS(409, "EXECUTION_IN_PROGRESS", "진행 중인 일이 있어요. 끝난 뒤에 다시 시도해 주세요.");

    private final int status;
    private final String code;
    private final String message;
}
