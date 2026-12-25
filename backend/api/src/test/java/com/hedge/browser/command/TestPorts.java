package com.hedge.browser.command;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.hedge.agent.tool.AskCall;
import com.hedge.browser.command.ApprovedPlanReader.ApprovedPlan;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;

// 승인 카드 없이 제안만 넣고 시험하려고 승인한 내용만 테스트가 정함. 작업 상태, 사이트 권한, 큐는 실제 구현
// 승인까지 연결한 확인은 com.hedge.integration의 테스트
@TestConfiguration
class TestPorts {

    static final AtomicBoolean QUEUE_FAILS = new AtomicBoolean();

    @Bean
    @Primary
    ApprovedPlanReader fixedPlanReader(JdbcTemplate jdbcTemplate) {
        return (taskId, planVersion) -> jdbcTemplate.queryForList("""
                SELECT input_values FROM planned_actions WHERE task_id = ? AND plan_version = ? AND status = 'APPROVED'
                """, String.class, taskId, planVersion).stream().findFirst()
            .map(json -> new ApprovedPlan(BrowserCommandTestSupport.JSON.readValue(
                json, new TypeReference<List<AskCall.Field>>() { }), BrowserCommandTestSupport.TARGET,
                findProposedScreen(jdbcTemplate, taskId), 3));
    }

    // 테스트에서는 작업이 처음 읽은 화면을 보고 제안한 것으로 봄
    private static long findProposedScreen(JdbcTemplate jdbcTemplate, long taskId) {
        return jdbcTemplate.queryForObject("""
            SELECT COALESCE(MIN(id), 0) FROM browser_commands WHERE task_id = ? AND type = 'READ' AND status = 'DONE'
            """, Long.class, taskId);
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
}
