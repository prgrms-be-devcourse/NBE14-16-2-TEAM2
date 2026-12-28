package com.hedge.api.task;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.task.CardAnswerService;
import com.hedge.task.TaskRef;
import com.hedge.task.TaskStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class CardAnswerController {

    private static final String IDEMPOTENCY_KEY = "[!-~]{1,64}"; // 공백 없는 ASCII

    private final CardAnswerService cardAnswerService;

    // 질문, 사이트 허용, 직접 하기 카드의 답을 접수만 함. 이어서 하는 일은 워커가 처리하므로 202
    // Idempotency-Key는 형식만 확인. 같은 키의 응답을 돌려주는 처리는 HEDGEV2-22에서 추가
    @PostMapping("/api/tasks/{taskId}/messages")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AnswerResponse answer(
        @AuthenticationPrincipal Long userId,
        @RequestHeader("Device-Id") Long deviceId,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @PathVariable Long taskId,
        @Valid @RequestBody AnswerRequest request
    ) {
        // 헤더에 @Pattern을 붙이면 본문 오류까지 다른 예외로 바뀌어 errors에 필드별 이유가 들어가지 않음
        if (!idempotencyKey.matches(IDEMPOTENCY_KEY)) {
            throw new BusinessException(CommonErrorCode.INVALID_INPUT);
        }
        TaskRef task = cardAnswerService.answer(
            userId, deviceId, taskId, request.messageId().longValueExact(), request.optionId(), request.text());
        return new AnswerResponse(task.taskId(), task.status());
    }

    /**
     * optionId와 text는 둘 중 하나만. 카드마다 받을 수 있는 답이 달라 서비스에서 확인.
     *
     * @param messageId Long으로 받으면 1.5가 1로 바뀌어 다른 카드에 답하게 되므로 그대로 받아 검사
     */
    public record AnswerRequest(
        @NotNull(message = "필수예요.") @Min(value = 1, message = "1 이상이어야 해요.")
        @Digits(integer = 18, fraction = 0, message = "정수여야 해요.") BigDecimal messageId,
        String optionId,
        @Size(min = 1, max = 1000, message = "1~1000자로 입력해 주세요.") String text
    ) {
        public AnswerRequest {
            text = text == null ? null : text.strip();
        }
    }

    public record AnswerResponse(Long taskId, TaskStatus status) {
    }
}
