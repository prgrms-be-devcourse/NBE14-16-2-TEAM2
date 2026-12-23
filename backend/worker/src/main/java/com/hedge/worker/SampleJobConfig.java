package com.hedge.worker;

import com.github.kagkarlsson.scheduler.task.helper.OneTimeTask;
import com.github.kagkarlsson.scheduler.task.helper.Tasks;
import com.hedge.task.queue.QueueJobs;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

// api → DB → worker 연결 확인용 예제. 새 작업도 이 모양으로 Bean을 등록하면 자동으로 실행됨
// 주의: 실패하거나 워커가 죽으면 기본 설정으로 다시 실행됨
//       사이트에 쓰는 작업은 재실행 전에 이미 반영됐는지 확인 필요
@Slf4j
@Configuration
public class SampleJobConfig {

    @Bean
    public OneTimeTask<Void> sampleJob() {
        return Tasks.oneTime(QueueJobs.SAMPLE)
            .execute((instance, context) -> log.info("Sample job done: {}", instance.getId()));
    }
}
