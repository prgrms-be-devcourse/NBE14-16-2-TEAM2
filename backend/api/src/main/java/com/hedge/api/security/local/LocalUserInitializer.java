package com.hedge.api.security.local;

import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

// 임시 사용자를 DB에도 저장. 없으면 tasks처럼 users를 가리키는 테이블에 저장할 수 없음
@Component
@Profile("local")
@RequiredArgsConstructor
class LocalUserInitializer implements ApplicationRunner {

    static final Long LOCAL_USER_ID = 1L;

    private final JdbcTemplate jdbcTemplate;

    @Override
    public void run(ApplicationArguments args) {
        // password_hash가 올바른 해시가 아니라서 이 계정으로는 로그인할 수 없음
        jdbcTemplate.update("""
            INSERT IGNORE INTO users (id, email, password_hash, created_at, updated_at)
            VALUES (?, 'local@hedge.test', '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """, LOCAL_USER_ID);
    }
}
