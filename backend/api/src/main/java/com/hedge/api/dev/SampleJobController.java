package com.hedge.api.dev;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.hedge.task.queue.QueueJobs;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

// api → DB → worker 연결 확인용 예제. 실제 작업이 생기면 삭제
@RestController
@Profile("local")
@RequiredArgsConstructor
public class SampleJobController {

    private final SchedulerClient schedulerClient;

    @PostMapping("/api/dev/sample-jobs")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public SampleJobResponse create(@AuthenticationPrincipal Long userId) {
        String jobId = UUID.randomUUID().toString();
        schedulerClient.scheduleIfNotExists(QueueJobs.SAMPLE.instance(jobId).scheduledTo(Instant.now()));
        return new SampleJobResponse(jobId, userId);
    }

    public record SampleJobResponse(String jobId, Long userId) {
    }
}
