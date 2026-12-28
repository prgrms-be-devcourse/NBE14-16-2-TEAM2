package com.hedge.task;

/**
 * 사이트 허용 카드의 답을 처리하는 통로. 허용 저장, 거절 기록, 대화, 상태 전환, 큐 등록을 모두 구현이 맡음.
 * 구현은 com.hedge.browser.command의 SitePermissionAnswersAdapter.
 */
public interface SitePermissionAnswers {

    /**
     * 기기(FOR UPDATE)와 작업을 이 순서로 잠그고 작업의 폰까지 정한 트랜잭션(READ_COMMITTED) 안에서 호출됨.
     * 새 트랜잭션을 열면 안 됨.
     *
     * @param optionId 카드에 있는 선택지. ALLOW나 DENY
     * @return ACCEPTED가 아니면 아무것도 바꾸지 않은 것
     */
    EventOutcome answer(long userId, long deviceId, long taskId, long messageId, String optionId);
}
