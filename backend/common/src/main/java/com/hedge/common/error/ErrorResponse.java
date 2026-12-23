package com.hedge.common.error;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;
import java.util.Map;

// 실패 응답 전용. 성공 응답은 감싸지 않은 DTO 그대로 반환
public record ErrorResponse(
    String code,
    String message,
    List<FieldError> errors, // 없으면 빈 배열
    @JsonInclude(JsonInclude.Include.NON_EMPTY) Map<String, Object> details // 없으면 응답에서 생략
) {

    public static ErrorResponse of(ErrorCode errorCode) {
        return new ErrorResponse(errorCode.getCode(), errorCode.getMessage(), List.of(), Map.of());
    }

    public static ErrorResponse of(ErrorCode errorCode, List<FieldError> errors) {
        return new ErrorResponse(errorCode.getCode(), errorCode.getMessage(), List.copyOf(errors), Map.of());
    }

    public static ErrorResponse of(BusinessException e) {
        ErrorCode errorCode = e.getErrorCode();
        return new ErrorResponse(errorCode.getCode(), errorCode.getMessage(), List.of(), e.getDetails());
    }

    // 입력값은 넣지 않음. 비밀번호 같은 값이 응답에 노출되는 것을 방지
    public record FieldError(String field, String reason) {
    }
}
