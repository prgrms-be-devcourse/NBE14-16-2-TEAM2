package com.hedge.task.approval;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

// 화면과 제출 여부를 테스트가 정함. 작업, 제안, 사이트 권한, 큐는 실제 구현. 화면까지 연결한 확인은 com.hedge.integration의 테스트
@TestConfiguration
class TestPorts {

    static final AtomicBoolean QUEUE_FAILS = new AtomicBoolean();

    @Bean
    @Primary
    FakeBrowser fakeBrowser() {
        return new FakeBrowser();
    }

    @Bean
    @Primary
    TaskQueue failingQueue(ObjectProvider<SchedulerClient> schedulerClient) {
        return new TaskQueue(schedulerClient) {
            @Override
            public void enqueue(TaskRun run) {
                super.enqueue(run);
                if (QUEUE_FAILS.get()) {
                    throw new IllegalStateException("queue failed");
                }
            }
        };
    }

    static class FakeBrowser implements ApprovalBrowser {

        Screen screen;
        boolean submitted;
        Outcome outcome = Outcome.UNKNOWN;

        @Override
        public Optional<Screen> findLatestScreen(long taskId, long deviceId) {
            return Optional.ofNullable(screen);
        }

        @Override
        public boolean mayHaveSubmitted(long taskId) {
            return submitted;
        }

        @Override
        public Outcome findOutcome(long planId) {
            return outcome;
        }
    }
}
