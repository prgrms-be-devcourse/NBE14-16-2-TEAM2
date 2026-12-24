package com.hedge.task.queue;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
public class TaskQueue {

    // 워커에서는 Scheduler가 처리 코드를, 처리 코드가 이 클래스를 필요로 해서 쓸 때 꺼냄
    private final ObjectProvider<SchedulerClient> schedulerClient;

    // 작업 저장과 함께 커밋되거나 함께 취소되도록 트랜잭션 안에서만 호출
    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(TaskRun run) {
        schedulerClient.getObject()
            .scheduleIfNotExists(QueueJobs.AGENT_RUN.instance(run.jobId()).scheduledTo(Instant.now()));
    }
}
