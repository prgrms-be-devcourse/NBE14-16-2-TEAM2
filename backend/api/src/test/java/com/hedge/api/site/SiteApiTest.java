package com.hedge.api.site;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 다른 사용자의 접근도 시험하므로 사용자가 고정된 local 프로필을 쓰지 않음. 취소는 mock 없이 실제 구현으로 확인
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class SiteApiTest {

    private static final long USER = 1;
    private static final long OTHER_USER = 2;
    private static final long SITE_ID = 51;
    private static final String SITE = "https://example.com";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @BeforeEach
    void resetData() {
        for (String table : List.of("browser_commands", "planned_actions", "site_permissions", "task_messages", "tasks",
            "devices", "users", "scheduled_tasks")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        jdbcTemplate.update("""
            INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES
            (1, 'a@hedge.test', '!', NOW(6), NOW(6)), (2, 'b@hedge.test', '!', NOW(6), NOW(6))
            """);
        jdbcTemplate.update("""
            INSERT INTO devices (id, user_id, install_id, created_at, updated_at) VALUES (11, 1, UUID(), NOW(6), NOW(6))
            """);
        insertSite(SITE_ID, USER, SITE, "2027-01-05 00:00:20.987654");
    }

    @Test
    @DisplayName("내가 허용한 사이트만 최근에 허용한 순서로, 시각은 한국 시간으로 조회")
    void listsAllowedSites() throws Exception {
        insertSite(52, USER, "https://newer.example.com", "2027-01-06 00:00:00");
        insertSite(53, USER, "https://revoked.example.com", "2027-01-07 00:00:00");
        jdbcTemplate.update("UPDATE site_permissions SET status = 'REVOKED', revoked_at = NOW(6) WHERE id = 53");
        insertSite(54, OTHER_USER, "https://other.example.com", "2027-01-08 00:00:00");

        list(USER).andExpect(status().isOk()).andExpect(content().json("""
            {"sites": [
              {"siteId": 52, "siteOrigin": "https://newer.example.com", "allowedAt": "2027-01-06T09:00:00+09:00"},
              {"siteId": 51, "siteOrigin": "https://example.com", "allowedAt": "2027-01-05T09:00:20+09:00"}
            ]}
            """, JsonCompareMode.STRICT));
    }

    @Test
    @DisplayName("해제하면 본문 없는 204이고 목록에서 빠짐. 다시 해제해도 204")
    void revokesOnce() throws Exception {
        revoke(USER, SITE_ID).andExpect(status().isNoContent()).andExpect(content().string(""));
        list(USER).andExpect(content().json("{\"sites\": []}", JsonCompareMode.STRICT));
        revoke(USER, SITE_ID).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("다른 사용자의 사이트와 없는 사이트는 똑같이 404이고 해제하지 않음")
    void hidesOtherUsersSite() throws Exception {
        revoke(OTHER_USER, SITE_ID).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"));
        revoke(USER, 999).andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"));
        assertThat(siteStatus()).isEqualTo("ALLOWED");
    }

    @Test
    @DisplayName("해제한 사이트의 제안과 아직 전달하지 않은 명령을 취소하고, 다른 사이트의 작업은 그대로 둠")
    void cancelsPendingWork() throws Exception {
        insertSite(52, USER, "https://other-site.example.com", "2027-01-06 00:00:00");
        insertTask(35, "AWAITING_APPROVAL", false);
        insertPlan(71, 35, SITE_ID, "PENDING");
        insertTask(36, "PLANNING", false);
        insertCommand(501, 36, null, SITE, "PENDING");
        insertTask(37, "AWAITING_APPROVAL", false);
        insertPlan(72, 37, 52, "PENDING");
        insertTask(38, "PLANNING", false);
        insertCommand(502, 38, null, "https://other-site.example.com", "PENDING");

        revoke(USER, SITE_ID).andExpect(status().isNoContent());

        assertThat(statusOf("planned_actions", 71)).isEqualTo("CANCELED");
        assertThat(statusOf("browser_commands", 501)).isEqualTo("CANCELED");
        assertThat(statusOf("tasks", 35)).isEqualTo("CANCELED");
        assertThat(statusOf("tasks", 36)).isEqualTo("CANCELED");
        assertThat(statusOf("planned_actions", 72)).isEqualTo("PENDING");
        assertThat(statusOf("browser_commands", 502)).isEqualTo("PENDING");
        assertThat(statusOf("tasks", 37)).isEqualTo("AWAITING_APPROVAL");
        assertThat(statusOf("tasks", 38)).isEqualTo("PLANNING");
    }

    @Test
    @DisplayName("전달한 쓰기의 결과를 기다리면 409이고 아무것도 바꾸지 않음")
    void rejectsWhileExecuting() throws Exception {
        insertTask(35, "EXECUTING", false);
        insertPlan(71, 35, SITE_ID, "APPROVED");
        insertCommand(501, 35, 71L, SITE, "SENT");

        expectExecutionInProgress();
        assertThat(statusOf("tasks", 35)).isEqualTo("EXECUTING");
        assertThat(statusOf("planned_actions", 71)).isEqualTo("APPROVED");
        assertThat(statusOf("browser_commands", 501)).isEqualTo("SENT");
    }

    // 계약 1.2.0과 Notion 명세의 동작. 204로 바꾸는 변경안은 open-questions의 Q16에서 정함
    @Test
    @DisplayName("작업이 끝났어도 반영 여부를 확인하는 중이면 409")
    void rejectsWhileReconciling() throws Exception {
        insertTask(35, "CANCELED", true);
        insertPlan(71, 35, SITE_ID, "APPROVED");
        insertCommand(501, 35, 71L, SITE, "FAILED");

        expectExecutionInProgress();
    }

    @Test
    @DisplayName("로그인하지 않으면 401이고, 숫자가 아닌 ID는 400")
    void rejectsInvalidRequests() throws Exception {
        mockMvc.perform(get("/api/sites")).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));
        mockMvc.perform(delete("/api/sites/{siteId}", SITE_ID)).andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/sites/abc").with(authentication(user(USER))))
            .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        assertThat(siteStatus()).isEqualTo("ALLOWED");
    }

    private void expectExecutionInProgress() throws Exception {
        revoke(USER, SITE_ID).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("EXECUTION_IN_PROGRESS"));
        assertThat(siteStatus()).isEqualTo("ALLOWED");
    }

    private ResultActions list(long userId) throws Exception {
        return mockMvc.perform(get("/api/sites").with(authentication(user(userId))));
    }

    private ResultActions revoke(long userId, long siteId) throws Exception {
        return mockMvc.perform(delete("/api/sites/{siteId}", siteId).with(authentication(user(userId))));
    }

    private static UsernamePasswordAuthenticationToken user(long userId) {
        return UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of());
    }

    private String siteStatus() {
        return statusOf("site_permissions", SITE_ID);
    }

    private String statusOf(String table, long id) {
        return jdbcTemplate.queryForObject("SELECT status FROM " + table + " WHERE id = ?", String.class, id);
    }

    private void insertSite(long id, long userId, String siteOrigin, String allowedAt) {
        jdbcTemplate.update("""
            INSERT INTO site_permissions (id, user_id, site_origin, status, allowed_at, created_at, updated_at)
            VALUES (?, ?, ?, 'ALLOWED', ?, NOW(6), NOW(6))
            """, id, userId, siteOrigin, allowedAt);
    }

    private void insertTask(long id, String status, boolean reconciliationRequired) {
        jdbcTemplate.update("""
            INSERT INTO tasks (id, user_id, device_id, type, source, status, reconciliation_required,
                               created_at, updated_at)
            VALUES (?, 1, 11, 'CHAT', 'USER', ?, ?, NOW(6), NOW(6))
            """, id, status, reconciliationRequired);
    }

    private void insertPlan(long id, long taskId, long siteId, String status) {
        jdbcTemplate.update("""
            INSERT INTO planned_actions (id, task_id, site_permission_id, plan_version, target_url, title, input_values,
                                         status, approved_at, created_at)
            VALUES (?, ?, ?, 1, 'https://example.com/apply', '모임 신청', '[]', ?,
                    IF(? = 'PENDING', NULL, NOW(6)), NOW(6))
            """, id, taskId, siteId, status, status);
    }

    // 제안이 있으면 쓰기, 없으면 읽기
    private void insertCommand(long id, long taskId, Long planId, String siteOrigin, String status) {
        jdbcTemplate.update("""
            INSERT INTO browser_commands (id, task_id, planned_action_id, command_no, type, is_write, payload, status,
                                          expires_at, created_at)
            VALUES (?, ?, ?, 1, ?, ?, JSON_OBJECT('siteOrigin', ?), ?, NOW(6) + INTERVAL 30 SECOND, NOW(6))
            """, id, taskId, planId, planId == null ? "READ" : "CLICK", planId != null, siteOrigin, status);
    }
}
