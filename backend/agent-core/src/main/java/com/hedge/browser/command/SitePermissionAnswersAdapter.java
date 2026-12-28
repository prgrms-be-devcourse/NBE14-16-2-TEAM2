package com.hedge.browser.command;

import com.hedge.task.EventOutcome;
import com.hedge.task.SitePermissionAnswers;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 카드의 답을 받는 API가 사이트 허용 카드의 처리를 맡기는 통로. 저장은 모두 SitePermissionAnswerService에서만 함
@Component
@RequiredArgsConstructor
class SitePermissionAnswersAdapter implements SitePermissionAnswers {

    private final SitePermissionAnswerService answerService;

    @Override
    public EventOutcome answer(long userId, long deviceId, long taskId, long messageId, String optionId) {
        return answerService.answer(userId, deviceId, taskId, messageId, optionId);
    }
}
