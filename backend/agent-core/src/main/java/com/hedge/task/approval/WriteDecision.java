package com.hedge.task.approval;

import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.ToolErrorCode;
import java.util.List;

// 화면 조작을 명령으로 만들어도 되는지에 대한 서버의 판단
public sealed interface WriteDecision {

    // 승인이 필요 없는 조작. 사이트 허용은 따로 확인해야 함
    record Read() implements WriteDecision {
    }

    /**
     * 승인된 쓰기. 값은 넣지 않으며, 전달할 때 {@link ApprovedPlanService#findApproved}에서 꺼냄.
     *
     * @param planId          browser_commands.planned_action_id
     * @param screenCommandId 번호를 고른 화면을 보낸 명령의 ID
     * @param submitNo        누를 제출 버튼. INPUT이면 null
     * @param inputs          INPUT은 채울 칸, 제출은 비교할 칸 전부. field는 승인된 항목 이름
     */
    record Write(
        long planId, int planVersion, PlanSnapshot approved, long screenCommandId, Integer submitNo,
        List<ActCall.Input> inputs
    ) implements WriteDecision {
    }

    // 명령을 만들지 않고 도구의 실패로 돌려줌
    record Denied(ToolErrorCode errorCode) implements WriteDecision {
    }
}
