package com.hedge.agent.loop;

// 작업의 모델 호출 횟수(tasks.model_call_count). B가 com.hedge.task에서 구현
public interface ModelCallCounter {

    // 모델을 부르기 직전에 호출. limit보다 적게 불렀으면 1을 더해 바로 저장하고 true, 아니면 false
    // 중간에 죽어도 횟수가 남도록 루프와 다른 트랜잭션으로 저장
    boolean tryIncrease(long taskId, int limit);
}
