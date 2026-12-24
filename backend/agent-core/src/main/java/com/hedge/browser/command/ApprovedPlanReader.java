package com.hedge.browser.command;

import com.hedge.agent.tool.AskCall;
import java.util.List;
import java.util.Optional;

// 승인된 제안을 읽는 통로(ApprovedPlanAdapter). 작업 행을 잠근 트랜잭션에서 호출됨
interface ApprovedPlanReader {

    // 승인된 최신 제안이 아니면 빈 값
    Optional<ApprovedPlan> findApproved(long taskId, int planVersion);

    /**
     * target, screenCommandId, submitNo는 승인할 때 저장한 뒤 바뀌지 않는 원본이어야 함.
     *
     * @param fields          승인한 값 전부
     * @param target          승인한 제출 대상
     * @param screenCommandId 제안할 때의 화면을 보낸 명령의 ID. 지금 화면의 구조를 이 화면과 비교
     * @param submitNo        그 화면에서 고른 제출 버튼의 번호
     */
    record ApprovedPlan(List<AskCall.Field> fields, SubmissionTarget target, long screenCommandId, int submitNo) {
    }
}
