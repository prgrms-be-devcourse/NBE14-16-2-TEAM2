package com.hedge.api.error;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.common.error.ErrorCode;
import com.hedge.common.error.ErrorResponse;
import java.util.List;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

// 컨트롤러에서 난 예외를 모두 ErrorResponse로 변환
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ErrorResponse> handleBusiness(BusinessException e) {
        if (e.getErrorCode().getStatus() >= 500) {
            log.error("Business exception: {}", e.getErrorCode().getCode(), e);
        }
        return ResponseEntity.status(e.getErrorCode().getStatus()).body(ErrorResponse.of(e));
    }

    // 401, 403은 SecurityErrorHandler가 응답. 여기서 잡으면 500으로 바뀌므로 다시 던짐
    @ExceptionHandler({AuthenticationException.class, AccessDeniedException.class})
    public void rethrowSecurityException(RuntimeException e) {
        throw e;
    }

    // 예상하지 못한 예외. 자세한 내용은 로그에만 남김
    @ExceptionHandler(Exception.class)
    public ResponseEntity<ErrorResponse> handleUnexpected(Exception e) {
        log.error("Unexpected exception", e);
        return ResponseEntity.internalServerError().body(ErrorResponse.of(CommonErrorCode.INTERNAL_ERROR));
    }

    // @Valid 검증 실패. 필드별 이유를 errors에 담음
    @Override
    protected ResponseEntity<Object> handleMethodArgumentNotValid(
        MethodArgumentNotValidException e, HttpHeaders headers, HttpStatusCode status, WebRequest request
    ) {
        List<ErrorResponse.FieldError> errors = e.getBindingResult().getFieldErrors().stream()
            .map(error -> new ErrorResponse.FieldError(error.getField(), toReason(error)))
            .toList();
        ErrorResponse body = ErrorResponse.of(CommonErrorCode.INVALID_INPUT, errors);
        return super.handleExceptionInternal(e, body, headers, status, request);
    }

    // 404, 405, 잘못된 JSON처럼 Spring이 만든 오류의 본문도 같은 형식으로 교체
    @Override
    protected ResponseEntity<Object> handleExceptionInternal(
        Exception e, Object body, HttpHeaders headers, HttpStatusCode status, WebRequest request
    ) {
        if (status.is5xxServerError()) {
            log.error("Spring MVC exception", e);
        }
        return super.handleExceptionInternal(e, ErrorResponse.of(toErrorCode(status)), headers, status, request);
    }

    // 형식이 틀린 값의 기본 메시지에는 입력값이 들어 있어 고정 문구로 대체
    private String toReason(FieldError error) {
        return error.isBindingFailure() ? "형식이 올바르지 않아요." : error.getDefaultMessage();
    }

    private ErrorCode toErrorCode(HttpStatusCode status) {
        if (status.value() == 404) {
            return CommonErrorCode.NOT_FOUND;
        }
        return status.is4xxClientError() ? CommonErrorCode.INVALID_INPUT : CommonErrorCode.INTERNAL_ERROR;
    }
}
