package com.hedge.task;

import com.hedge.agent.loop.ToolStep;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.UserReply;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 사용자가 답한 질문과 직접 하기 카드를 루프의 기록으로 되살림. 글이 같은 카드가 여러 개여도 카드 ID로 구분함
// 사이트 허용은 모델이 부른 도구가 아니라서 넣지 않음. 허용하지 않은 주소는 거절된 명령으로 기록됨(HEDGEV2-18)
@Component
@RequiredArgsConstructor
class CardAnswerHistory implements ToolHistorySource {

    private final TaskMessageRepository messageRepository;

    @Override
    public List<CompletedStep> findCompleted(long taskId) {
        Map<Long, TaskMessage> messages = new LinkedHashMap<>();
        messageRepository.findByTaskIdAndIdGreaterThanOrderById(taskId, 0L)
            .forEach(message -> messages.put(message.getId(), message));
        return messages.values().stream()
            .flatMap(message -> CardReply.of(message)
                .map(reply -> new CompletedStep(
                    message.getCreatedAt(), toStep(messages.get(reply.messageId()), message))).stream())
            .toList();
    }

    private static ToolStep toStep(TaskMessage message, TaskMessage answer) {
        Card card = new Card(message.getType(), message.getContent(), message.getPayload());
        return switch (card.type()) {
            case QUESTION -> new ToolStep(
                AskCall.question(card.content(), card.optionLabels()),
                ToolResult.success(new UserReply(UserReply.Type.ANSWERED, answer.getContent())));
            case HANDOFF -> new ToolStep(
                AskCall.handoff(card.content(), AskCall.HandoffReason.valueOf((String) card.payload().get("reason"))),
                ToolResult.success(new UserReply(UserReply.Type.CONTINUED, null)));
            default -> throw new IllegalStateException("Not a card answered here: " + message.getId());
        };
    }
}
