package com.hedge.api.task;

import com.hedge.task.ConversationService;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class MessageController {

    private final ConversationService conversationService;

    // 진행 중인 작업이 있으면 앱이 2초마다 호출
    @GetMapping("/api/messages")
    public MessagesResponse find(
        @AuthenticationPrincipal Long userId,
        @RequestParam(required = false) Long before,
        @RequestParam(required = false) Long after,
        @RequestParam(defaultValue = "30") @Min(1) @Max(100) int limit
    ) {
        return MessagesResponse.from(conversationService.find(userId, before, after, limit));
    }
}
