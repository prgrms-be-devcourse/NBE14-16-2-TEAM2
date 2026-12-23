package com.hedge.common.error;

import java.util.Map;
import lombok.Getter;

// 업무 규칙 위반. api의 GlobalExceptionHandler가 ErrorResponse로 변환
@Getter
public class BusinessException extends RuntimeException {

    private final ErrorCode errorCode;
    private final Map<String, Object> details; // 응답에 그대로 노출. 민감 정보 금지

    public BusinessException(ErrorCode errorCode) {
        this(errorCode, Map.of(), null);
    }

    // 앱이 화면에 쓸 추가 정보가 있을 때. 예: 최신 planVersion
    public BusinessException(ErrorCode errorCode, Map<String, Object> details) {
        this(errorCode, details, null);
    }

    // 원인 예외가 있을 때. 원인은 로그에만 남음
    public BusinessException(ErrorCode errorCode, Throwable cause) {
        this(errorCode, Map.of(), cause);
    }

    private BusinessException(ErrorCode errorCode, Map<String, Object> details, Throwable cause) {
        super(errorCode.getMessage(), cause);
        this.errorCode = errorCode;
        this.details = Map.copyOf(details);
    }
}
