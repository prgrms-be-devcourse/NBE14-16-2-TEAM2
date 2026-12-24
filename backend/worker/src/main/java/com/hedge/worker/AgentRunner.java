package com.hedge.worker;

import com.hedge.agent.loop.AgentLoop;
import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult;
import com.hedge.task.TaskRunService;
import com.hedge.task.queue.TaskRun;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

// 루프 한 번 실행. 폰이나 사용자를 기다리지 않고, 모델을 부르는 동안 트랜잭션이나 잠금도 없음
@Slf4j
@Component
@RequiredArgsConstructor
public class AgentRunner {

    private final TaskRunService taskRunService;
    private final AgentLoop agentLoop;

    public void run(TaskRun run) {
        Optional<LoopInput> input = taskRunService.start(run);
        if (input.isEmpty()) {
            log.info("Agent run skipped: {}", run.jobId());
            return;
        }
        LoopResult result = agentLoop.run(input.get());
        if (!taskRunService.apply(run, result)) {
            log.info("Agent run result discarded: {}", run.jobId());
        }
    }
}
