package com.hedge.common.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

// common에 두어 api와 worker 어느 쪽에서 저장해도 시각을 자동 기록
@Configuration
@EnableJpaAuditing
public class JpaAuditingConfig {
}
