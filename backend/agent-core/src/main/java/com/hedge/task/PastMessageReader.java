package com.hedge.task;

import com.hedge.agent.loop.PastMessages;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// 모델 비용이 대화 길이만큼 늘지 않게 최근 메시지만, 정해진 글자 수까지만 돌려줌
@Component
@RequiredArgsConstructor
class PastMessageReader implements PastMessages {

    static final int MAX_MESSAGES = 20;
    static final int MAX_CONTENT_LENGTH = 1_000;
    static final int MAX_TOTAL_LENGTH = 8_000;

    // 앞에서 처리한 일을 가리킬 때 필요한 항목. 승인 번호 같은 서버 내부 값은 넣지 않음
    private static final List<String> CARD_KEYS = List.of("title", "targetUrl", "fields", "status");

    private final TaskMessageRepository messageRepository;

    // 사용자는 작업의 첫 메시지에서 정함. 다른 사용자의 대화가 섞일 수 없음
    @Override
    @Transactional(readOnly = true)
    public List<PastMessage> findBefore(long taskId) {
        return messageRepository.findFirstByTaskIdOrderById(taskId)
            .map(first -> trim(messageRepository.findByUserIdAndIdLessThanOrderByIdDesc(
                first.getUserId(), first.getId(), Limit.of(MAX_MESSAGES))))
            .orElse(List.of());
    }

    // 최근 것부터 담다가 글자 수를 넘으면 멈춤
    private List<PastMessage> trim(List<TaskMessage> newestFirst) {
        LinkedList<PastMessage> past = new LinkedList<>();
        int length = 0;
        for (TaskMessage message : newestFirst) {
            PastMessage converted = convert(message);
            length += converted.content().length() + converted.card().toString().length();
            if (length > MAX_TOTAL_LENGTH) {
                break;
            }
            past.addFirst(converted);
        }
        return past;
    }

    private PastMessage convert(TaskMessage message) {
        Map<String, Object> card = new LinkedHashMap<>();
        if (message.getType() == MessageType.PLAN || message.getType() == MessageType.RESULT) {
            Map<String, Object> payload = message.publicPayload();
            CARD_KEYS.stream().filter(key -> payload.get(key) != null).forEach(key -> card.put(key, payload.get(key)));
        }
        String content = message.getContent();
        return new PastMessage(message.getRole().name(),
            content.length() > MAX_CONTENT_LENGTH ? content.substring(0, MAX_CONTENT_LENGTH) : content, card);
    }
}
