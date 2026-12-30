package com.hedge.task;

import com.hedge.agent.loop.PastMessages;
import com.hedge.agent.tool.ToolSpecs;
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
    static final int MAX_TOTAL_LENGTH = 8_000; // 모델에 보내는 JSON의 길이

    // 앞에서 처리한 일을 가리킬 때 필요한 항목만. 다른 사이트에 넣은 이름, 연락처 같은 값(fields)은 넘기지 않음
    private static final List<String> CARD_KEYS = List.of("title", "targetUrl", "status");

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
        int length = 1; // 배열의 괄호 두 개에서 마지막 쉼표를 뺀 것
        for (TaskMessage message : newestFirst) {
            PastMessage converted = convert(message);
            length += ToolSpecs.toJson(converted).length() + 1;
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
        return new PastMessage(message.getRole().name(), shorten(message.getContent()), card);
    }

    // 두 글자로 저장되는 이모지의 가운데를 자르지 않음
    private static String shorten(String content) {
        if (content.length() <= MAX_CONTENT_LENGTH) {
            return content;
        }
        boolean splitsEmoji = Character.isHighSurrogate(content.charAt(MAX_CONTENT_LENGTH - 1));
        return content.substring(0, splitsEmoji ? MAX_CONTENT_LENGTH - 1 : MAX_CONTENT_LENGTH);
    }
}
