package com.hedge.api.queue;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.jdbc.AutodetectJdbcCustomization;
import javax.sql.DataSource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;

// api는 큐에 등록만 하고 실행은 worker가 담당
@Configuration
public class QueueClientConfig {

    @Bean
    public SchedulerClient schedulerClient(DataSource dataSource) {
        // @Transactional 안에서 등록하면 작업 저장과 함께 커밋되거나 함께 취소됨
        DataSource transactional = new TransactionAwareDataSourceProxy(dataSource);
        return SchedulerClient.Builder.create(transactional)
            // worker의 always-persist-timestamp-in-utc와 같은 값이어야 함. MySQL 필수 설정
            .jdbcCustomization(new AutodetectJdbcCustomization(transactional, true))
            .build();
    }
}
