package com.hedge.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 배포 환경과 같은 기본 프로필. 실제 MySQL을 Docker로 띄워 테이블 SQL까지 확인
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class ApiSecurityTest {

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    @DisplayName("ERD v4의 테이블 12개 생성")
    void createsTables() {
        List<String> tables = jdbcTemplate.queryForList(
            "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE()", String.class);

        assertThat(tables).containsExactlyInAnyOrder(
            "users", "devices", "tasks", "task_messages", "site_permissions", "planned_actions",
            "browser_commands", "watches", "command_receipts", "llm_usage_logs", "schedules",
            "scheduled_tasks", "flyway_schema_history");
    }

    @Test
    @DisplayName("상태 확인은 로그인 없이 가능")
    void healthIsPublic() throws Exception {
        mockMvc.perform(get("/actuator/health"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("로그인하지 않은 요청은 공통 형식의 401. local 전용 주소도 열리지 않음")
    void rejectsAnonymous() throws Exception {
        mockMvc.perform(post("/api/dev/sample-jobs"))
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"))
            .andExpect(jsonPath("$.errors").isEmpty())
            .andExpect(jsonPath("$.details").doesNotExist());
    }
}
