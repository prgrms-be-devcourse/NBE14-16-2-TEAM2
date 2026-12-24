package com.hedge.task;

import com.hedge.agent.loop.ToolStep;
import java.time.Instant;
import java.util.List;

// 끝난 도구 호출을 저장한 곳. 폰의 명령(HEDGEV2-18)과 카드의 답(HEDGEV2-20)에서 하나씩 구현
public interface ToolHistorySource {

    // 끝나지 않은 호출은 넣지 않음. 워커가 모든 구현의 결과를 끝난 순서로 합침
    List<CompletedStep> findCompleted(long taskId);

    // 결과가 없는 호출을 넣으면 모델이 끝난 일로 보고 진행하므로 만들 수 없게 함
    record CompletedStep(Instant completedAt, ToolStep step) {

        public CompletedStep {
            if (completedAt == null || step == null || step.call() == null || step.result() == null) {
                throw new IllegalArgumentException("끝나지 않은 도구 호출입니다.");
            }
        }
    }
}
