package com.hedge.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.hedge.task.queue.QueueJobs;
import java.time.Instant;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class LocalProfileTest {

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    SchedulerClient schedulerClient;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Test
    @DisplayName("로그인 없이 임시 사용자 1번으로 요청하고, 작업이 큐에 등록됨")
    void enqueuesAsLocalUser() throws Exception {
        mockMvc.perform(post("/api/dev/sample-jobs"))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.userId").value(1));

        assertThat(count("SELECT COUNT(*) FROM users WHERE id = 1")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM scheduled_tasks WHERE task_name = 'sample'")).isEqualTo(1);
    }

    @Test
    @DisplayName("트랜잭션이 취소되면 큐 등록도 함께 취소")
    void rollsBackQueueWithTransaction() {
        transactionTemplate.executeWithoutResult(status -> {
            schedulerClient.scheduleIfNotExists(QueueJobs.SAMPLE.instance("rollback").scheduledTo(Instant.now()));
            status.setRollbackOnly();
        });

        assertThat(count("SELECT COUNT(*) FROM scheduled_tasks WHERE task_instance = 'rollback'")).isZero();
    }

    @Test
    @DisplayName("없는 주소는 공통 형식의 404")
    void returnsCommonNotFound() throws Exception {
        mockMvc.perform(get("/api/unknown"))
            .andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"));
    }

    private Integer count(String sql) {
        return jdbcTemplate.queryForObject(sql, Integer.class);
    }
}
