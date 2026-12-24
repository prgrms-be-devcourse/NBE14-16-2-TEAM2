/**
 * A 담당: 에이전트 루프와 대화 문맥.
 * 신청이나 예약 같은 내용은 모르고 도구의 규격만 사용. 작업당 모델 호출은 최대 20회.
 *
 * <p>워커(B)가 루프를 부르는 순서
 * <ol>
 *   <li>워커가 지난 기록을 모아 {@link com.hedge.agent.loop.AgentLoop#run}을 부름
 *   <li>루프는 폰이나 사용자가 필요해질 때까지 진행하고 {@link com.hedge.agent.loop.LoopResult}를 돌려주며 끝남
 *   <li>워커는 결과를 명령이나 카드로 저장하고 끝냄. 폰이나 사용자를 기다리지 않음
 *   <li>폰의 결과나 사용자의 답이 오면 작업을 큐에 다시 넣고 처음부터 반복
 * </ol>
 */
package com.hedge.agent.loop;
