package com.hedge.api.task;

import com.hedge.task.ConversationService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
public class TaskDetailController {

    private final ConversationService conversationService;

    // 푸시 알림을 눌렀거나 409를 받았을 때 앱이 호출
    @GetMapping("/api/tasks/{taskId}")
    public TaskDetailResponse find(
        @AuthenticationPrincipal Long userId, @PathVariable Long taskId, @RequestParam(required = false) Long after
    ) {
        return TaskDetailResponse.from(conversationService.findTask(userId, taskId, after));
    }
}
