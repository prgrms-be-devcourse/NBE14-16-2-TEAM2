package com.hedge.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.hedge.task.queue.QueueJobs;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
class SampleJobTest {

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    SchedulerClient schedulerClient;

    @Test
    @DisplayName("큐에 등록한 작업을 워커가 가져가 실행하고 큐에서 지움")
    void runsQueuedJob(CapturedOutput output) {
        schedulerClient.scheduleIfNotExists(QueueJobs.SAMPLE.instance("test-1").scheduledTo(Instant.now()));

        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            assertThat(output).contains("Sample job done: test-1");
            assertThat(schedulerClient.getScheduledExecution(QueueJobs.SAMPLE.instanceId("test-1"))).isEmpty();
        });
    }
}
