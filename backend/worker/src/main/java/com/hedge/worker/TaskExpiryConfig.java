package com.hedge.worker;

import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.github.kagkarlsson.scheduler.task.schedule.FixedDelay;
import com.hedge.task.queue.QueueJobs;
import java.time.Instant;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// 워커를 켜면 자동으로 시작됨. 큐에 하나만 있어 워커가 여러 개여도 한 번에 하나만 실행
@Configuration
public class TaskExpiryConfig {

    @Bean
    public RecurringTask<Void> taskExpiryJob(TaskExpirer taskExpirer) {
        return Tasks.recurring(QueueJobs.TASK_EXPIRY, FixedDelay.ofMinutes(1))
            .execute((instance, context) -> taskExpirer.run(Instant.now()));
    }
}
