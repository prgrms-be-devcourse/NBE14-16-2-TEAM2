package com.hedge.task;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// 대화에 메시지를 남기는 유일한 통로. 작업의 상태를 바꾸는 트랜잭션 안에서 호출
@Component
@RequiredArgsConstructor
class MessageWriter {

    // 질문과 승인에 답할 수 있는 시간
    static final Duration ANSWER_TIME = Duration.ofHours(24);

    private final TaskRepository taskRepository;
    private final TaskMessageRepository messageRepository;

    Long write(Task task, MessageRole role, MessageType type, String content, Map<String, Object> payload) {
        taskRepository.lockUser(task.getUserId());
        return messageRepository.saveAndFlush(new TaskMessage(task, role, type, content, payload)).getId();
    }

    void writeAgentText(Task task, String content) {
        write(task, MessageRole.AGENT, MessageType.TEXT, content, null);
    }

    // 카드를 저장하고 작업을 답을 기다리는 상태로 바꿈
    void showCard(Task task, Card card) {
        Long messageId = write(task, MessageRole.AGENT, card.type(), card.content(), card.payload());
        task.waitForUser(TaskStatus.AWAITING_INPUT, messageId, Instant.now().plus(ANSWER_TIME));
    }
}
