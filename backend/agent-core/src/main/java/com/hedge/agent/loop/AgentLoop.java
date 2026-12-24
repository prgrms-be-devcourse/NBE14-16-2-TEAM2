package com.hedge.agent.loop;

// 워커가 부르는 에이전트 루프. 구현은 A
public interface AgentLoop {

    LoopResult run(LoopInput input);
}
