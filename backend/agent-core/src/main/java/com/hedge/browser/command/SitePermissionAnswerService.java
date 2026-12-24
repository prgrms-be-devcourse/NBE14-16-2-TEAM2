package com.hedge.browser.command;

import com.hedge.browser.permission.SitePermissionCard;
import com.hedge.browser.permission.SitePermissionService;
import com.hedge.common.error.BusinessException;
import com.hedge.common.error.CommonErrorCode;
import com.hedge.task.Card;
import com.hedge.task.EventOutcome;
import com.hedge.task.MessageType;
import com.hedge.task.TaskStateService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

// 사이트 허용 카드에 답함. 답을 받는 API와 Idempotency-Key는 HEDGEV2-20, 22에서 연결
@Service
@RequiredArgsConstructor
public class SitePermissionAnswerService {

    private static final String ALLOW_TEXT = "허용";
    private static final String DENY_TEXT = "허용 안 함";

    private final TaskRows taskRows;
    private final TaskStateService taskStateService;
    private final SitePermissionService sitePermissionService;
    private final BrowserCommandService commandService;

    /**
     * 허용 저장, 대화, 작업 상태, 큐 등록은 모두 저장되거나 모두 취소됨. ACCEPTED가 아니면 아무것도 바꾸지 않음.
     *
     * @param userId    로그인한 사용자. 요청 본문의 값을 넘기면 안 됨
     * @param messageId 사용자가 답한 카드. 지금 기다리는 카드가 아니면 STALE
     * @param optionId  SitePermissionCard의 ALLOW나 DENY
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EventOutcome answer(long userId, long deviceId, long taskId, long messageId, String optionId) {
        boolean allow = switch (optionId) {
            case SitePermissionCard.ALLOW -> true;
            case SitePermissionCard.DENY -> false;
            default -> throw new BusinessException(CommonErrorCode.INVALID_INPUT);
        };
        if (!taskRows.lockDevice(userId, deviceId)) {
            throw new BusinessException(BrowserCommandErrorCode.DEVICE_NOT_REGISTERED);
        }
        taskStateService.lock(taskId)
            .filter(task -> task.userId() == userId && Long.valueOf(deviceId).equals(task.deviceId()))
            .orElseThrow(() -> new BusinessException(CommonErrorCode.NOT_FOUND));
        // 사이트와 주소는 앱의 요청이 아니라 저장된 카드에서 꺼냄
        Card card = taskStateService.findPendingCard(taskId, messageId).orElse(null);
        if (card != null && card.type() != MessageType.SITE_PERMISSION) {
            throw new BusinessException(CommonErrorCode.INVALID_INPUT);
        }
        EventOutcome outcome = taskStateService.answer(taskId, messageId);
        if (outcome != EventOutcome.ACCEPTED) {
            return outcome;
        }
        String siteOrigin = (String) card.payload().get("siteOrigin");
        // 카드를 보낸 뒤 금지된 사이트면 허용해도 저장되지 않음
        if (!allow || !sitePermissionService.allow(userId, siteOrigin)) {
            String url = (String) card.payload().get(LoopCommandIssuer.CARD_URL);
            commandService.saveDenied(
                taskId, null, CommandType.OPEN, CommandPayload.open(siteOrigin, url), ResultErrorCode.SITE_NOT_ALLOWED);
        }
        taskStateService.writeUserText(taskId, allow ? ALLOW_TEXT : DENY_TEXT);
        return outcome;
    }
}
