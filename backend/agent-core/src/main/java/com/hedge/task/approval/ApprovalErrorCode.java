package com.hedge.task.approval;

import com.hedge.common.error.ErrorCode;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
public enum ApprovalErrorCode implements ErrorCode {

    DEVICE_NOT_REGISTERED(400, "DEVICE_NOT_REGISTERED", "등록되지 않은 기기예요."),
    // details.currentPlanVersion 포함
    PLAN_OUTDATED(409, "PLAN_OUTDATED", "제안이 바뀌었어요. 새 제안을 확인해 주세요."),
    // details.currentStatus 포함. 기한이 지났으면 details.reason이 EXPIRED, 결과를 확인하는 중이면 RECONCILING
    INVALID_STATE(409, "INVALID_STATE", "지금은 승인할 수 없는 작업이에요."),
    // 명세에 없는 임시 코드. 거절(HEDGEV2-20)을 구현하면 삭제
    REJECT_NOT_SUPPORTED(501, "REJECT_NOT_SUPPORTED", "거절은 아직 지원하지 않아요.");

    private final int status;
    private final String code;
    private final String message;
}
