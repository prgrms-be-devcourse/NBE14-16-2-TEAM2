package com.hedge.worker;

import com.hedge.agent.loop.AgentLoop;
import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.ModelCallCounter;
import lombok.RequiredArgsConstructor;

// 작업의 상태만 시험할 때 쓰는 루프. 모델을 부르지 않고 요청을 그대로 되돌려 줌
@RequiredArgsConstructor
class FakeAgentLoop implements AgentLoop {

    private static final int MAX_CALLS = 20;

    private final ModelCallCounter modelCallCounter;

    @Override
    public LoopResult run(LoopInput input) {
        if (!modelCallCounter.tryIncrease(input.taskId(), MAX_CALLS)) {
            return new LoopResult.Stopped(LoopResult.Stopped.Reason.MODEL_CALL_LIMIT);
        }
        return new LoopResult.Answered("[가짜 응답] " + input.request());
    }
}
