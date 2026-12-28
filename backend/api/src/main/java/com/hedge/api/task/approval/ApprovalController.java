package com.hedge.api.task.approval;

import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.task.approval.ApprovalService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class ApprovalController {

    private static final String IDEMPOTENCY_KEY = "[!-~]{1,64}"; // 공백 없는 ASCII

    private final ApprovalService approvalService;

    // 승인은 접수만 하고 입력과 제출은 워커가 이어서 진행하므로 202. 거절은 바로 끝나므로 200
    // Idempotency-Key는 형식만 확인. 같은 키의 응답을 돌려주는 처리는 HEDGEV2-22에서 추가
    @PostMapping("/api/tasks/{taskId}/approval")
    public ResponseEntity<ApprovalResponse> decide(
        @AuthenticationPrincipal Long userId,
        @RequestHeader("Device-Id") Long deviceId,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @PathVariable Long taskId,
        @Valid @RequestBody ApprovalRequest request
    ) {
        // 헤더에 @Pattern을 붙이면 본문 오류까지 다른 예외로 바뀌어 errors에 필드별 이유가 들어가지 않음
        if (!idempotencyKey.matches(IDEMPOTENCY_KEY)) {
            throw new BusinessException(CommonErrorCode.INVALID_INPUT);
        }
        int planVersion = request.planVersion().intValueExact();
        if (request.decision().equals("REJECT")) {
            approvalService.reject(userId, deviceId, taskId, planVersion, request.reason());
            return ResponseEntity.ok(new ApprovalResponse(taskId, "REJECTED"));
        }
        approvalService.approve(userId, deviceId, taskId, planVersion);
        return ResponseEntity.accepted().body(new ApprovalResponse(taskId, "APPROVED"));
    }

    /**
     * enum과 int로 받으면 0이 APPROVE로, 1.5가 1로 바뀌어 승인되므로 그대로 받아 검사.
     *
     * @param reason 거절 이유. 승인할 때는 쓰지 않음
     */
    public record ApprovalRequest(
        @NotNull(message = "필수예요.") @Pattern(regexp = "APPROVE|REJECT", message = "APPROVE나 REJECT여야 해요.")
        String decision,
        @NotNull(message = "필수예요.") @Min(value = 1, message = "1 이상이어야 해요.")
        @Digits(integer = 9, fraction = 0, message = "정수여야 해요.") BigDecimal planVersion,
        @Size(max = 500, message = "500자까지 입력할 수 있어요.") String reason
    ) {
        public ApprovalRequest {
            reason = reason == null || reason.isBlank() ? null : reason.strip();
        }
    }

    public record ApprovalResponse(Long taskId, String status) {
    }
}
