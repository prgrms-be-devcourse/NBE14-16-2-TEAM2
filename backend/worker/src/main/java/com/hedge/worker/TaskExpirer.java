package com.hedge.worker;

import com.hedge.task.TaskExpiryService;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

// 기한이 지난 질문과 제안을 끝냄. 한 번에 처리하지 못한 작업은 다음 실행에서 이어 감
@Slf4j
@Component
@RequiredArgsConstructor
public class TaskExpirer {

    private final TaskExpiryService taskExpiryService;

    public void run(Instant now) {
        for (long taskId : taskExpiryService.findDue(now)) {
            try {
                if (taskExpiryService.expire(taskId, now)) {
                    log.info("Task {} expired", taskId);
                }
            } catch (RuntimeException e) { // 하나가 실패해도 나머지는 끝냄
                log.error("Task {} not expired", taskId, e);
            }
        }
    }
}
