package com.hedge.task;

import com.hedge.agent.loop.ModelCallCounter;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 확인과 증가를 UPDATE 하나로 처리해 동시에 불러도 한도를 넘지 않음. version은 바꾸지 않음. 바꾸면 루프의 결과가 버려짐
@Component
@RequiredArgsConstructor
class JdbcModelCallCounter implements ModelCallCounter {

    static final int MAX_CALLS = 20; // 부르는 쪽이 더 큰 값을 넘겨도 지키는 작업당 한도

    private final JdbcClient jdbcClient;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public boolean tryIncrease(long taskId, int limit) {
        return jdbcClient.sql("""
                UPDATE tasks SET model_call_count = model_call_count + 1 WHERE id = ? AND model_call_count < ?
                """)
            .params(taskId, Math.min(limit, MAX_CALLS))
            .update() == 1;
    }
}
