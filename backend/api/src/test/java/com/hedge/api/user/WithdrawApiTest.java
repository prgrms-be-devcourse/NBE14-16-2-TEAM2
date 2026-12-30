package com.hedge.api.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.user.UserRepository;
import com.jayway.jsonpath.JsonPath;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class WithdrawApiTest {

    private static final String PASSWORD = "hedge-1234!";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @MockitoSpyBean
    UserRepository userRepository;

    private String email;
    private long userId;
    private String token;

    @BeforeEach
    void signUp() throws Exception {
        email = "user-" + UUID.randomUUID() + "@hedge.test";
        userId = signUp(email);
        token = logIn(email);
    }

    @Test
    @DisplayName("탈퇴하면 사용자의 데이터가 모두 지워지고 다른 사용자의 데이터는 그대로임. 모델 사용량은 작업과의 연결만 끊음")
    void deletesOnlyOwnData() throws Exception {
        long otherId = signUp("other-" + UUID.randomUUID() + "@hedge.test");
        insertEverything(userId);
        insertEverything(otherId);
        List<String> tables = jdbcTemplate.queryForList("""
            SELECT table_name FROM information_schema.columns
            WHERE table_schema = DATABASE() AND column_name = 'user_id'
            """, String.class);
        // user_id가 있는 테이블을 추가하면 insertEverything과 UserDeletionService에도 추가
        assertThat(tables).isNotEmpty().allSatisfy(table -> assertThat(rows(table, userId)).as(table).isPositive());

        withdraw(PASSWORD).andExpect(status().isNoContent()).andExpect(content().string(""));

        assertThat(count("SELECT COUNT(*) FROM users WHERE id = ?", userId)).isZero();
        assertThat(tables).allSatisfy(table -> {
            assertThat(rows(table, userId)).as(table).isZero();
            assertThat(rows(table, otherId)).as(table).isPositive();
        });
        for (String table : List.of("planned_actions", "browser_commands")) {
            assertThat(count("SELECT COUNT(*) FROM " + table + " WHERE task_id = ?", userId)).as(table).isZero();
            assertThat(count("SELECT COUNT(*) FROM " + table + " WHERE task_id = ?", otherId)).as(table).isOne();
        }
        assertThat(count("SELECT COUNT(*) FROM llm_usage_logs WHERE call_no = ? AND task_id IS NULL", userId)).isOne();
    }

    @Test
    @DisplayName("탈퇴한 사용자의 토큰은 만료 전이라도 401. 같은 이메일로 다시 가입해도 이전 토큰은 쓸 수 없음")
    void rejectsTokenAfterWithdrawal() throws Exception {
        send(get("/api/settings"), token).andExpect(status().isOk());
        withdraw(PASSWORD).andExpect(status().isNoContent());

        assertRejected();
        assertThat(signUp(email)).isNotEqualTo(userId);
        assertRejected();
        send(get("/api/settings"), logIn(email)).andExpect(status().isOk());
    }

    @Test
    @DisplayName("사용자가 있는지 확인하지 못하면 401이 아니라 500. 앱이 로그인을 지우지 않게 함")
    void doesNotRejectTokenWhenLookupFails() throws Exception {
        doThrow(new DataAccessResourceFailureException("down")).when(userRepository).existsById(userId);

        send(get("/api/settings"), token).andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("COMMON_INTERNAL_ERROR"));
    }

    @Test
    @DisplayName("비밀번호가 틀리면 401, 비어 있으면 400, 토큰이 없으면 401이고 계정은 그대로임")
    void requiresPassword() throws Exception {
        withdraw("wrong-password").andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("AUTH_INVALID_CREDENTIALS"));
        for (String body : List.of("{\"password\":\"\"}", "{}")) {
            send(post("/api/users/me/withdraw").contentType(MediaType.APPLICATION_JSON).content(body), token)
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        mockMvc.perform(post("/api/users/me/withdraw").contentType(MediaType.APPLICATION_JSON)
                .content("{\"password\":\"%s\"}".formatted(PASSWORD)))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));

        send(get("/api/settings"), token).andExpect(status().isOk());
    }

    @Test
    @DisplayName("실행 중이거나 결과를 확인하는 작업이 있으면 409이고 아무것도 지우지 않음. 이미 끝난 작업은 막지 않음")
    void rejectsWhileExecuting() throws Exception {
        insertEverything(userId);
        for (String task : List.of("'EXECUTING', reconciliation_required = FALSE",
            "'EXECUTING', reconciliation_required = TRUE", "'AWAITING_INPUT', reconciliation_required = TRUE")) {
            jdbcTemplate.update("UPDATE tasks SET status = " + task + " WHERE id = ?", userId);
            withdraw(PASSWORD).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("EXECUTION_IN_PROGRESS"));
        }
        assertThat(rows("task_messages", userId)).isOne();
        assertThat(count("SELECT COUNT(*) FROM browser_commands WHERE task_id = ?", userId)).isOne();

        jdbcTemplate.update("UPDATE tasks SET status = 'CANCELED' WHERE id = ?", userId);
        withdraw(PASSWORD).andExpect(status().isNoContent());
    }

    @Test
    @DisplayName("탈퇴하는 동안 요청, 기기 등록, 설정 저장, 다른 탈퇴가 계속 와도 교착 없이 모두 지워지고 이후 요청은 401")
    void withdrawsWhileOtherRequestsArrive() throws Exception {
        long deadlocks = deadlocks();
        Set<String> statuses = ConcurrentHashMap.newKeySet();
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            for (int round = 0; round < 10; round++) {
                signUp();
                String current = token;
                long deviceId = ((Number) JsonPath.read(send(device(), current).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString(), "$.deviceId")).longValue();
                List<Callable<Void>> clients = IntStream.range(0, 8).<Callable<Void>>mapToObj(i -> () -> {
                    int status;
                    do { // 탈퇴가 끝나 거절될 때까지 계속 보냄
                        status = send(request(i, deviceId), current).andReturn().getResponse().getStatus();
                        statuses.add(List.of("withdraw", "device", "settings", "task").get(i % 4) + " " + status);
                    } while (status != 401);
                    return null;
                }).toList();
                for (Future<Void> client : executor.invokeAll(clients, 30, TimeUnit.SECONDS)) {
                    client.get();
                }
                assertThat(count("SELECT COUNT(*) FROM users WHERE id = ?", userId)).isZero();
                assertThat(rows("tasks", userId) + rows("devices", userId)).isZero();
            }
        }
        assertThat(statuses).contains("withdraw 204", "task 202", "device 200", "settings 200");
        assertThat(deadlocks()).isEqualTo(deadlocks);
    }

    private static MockHttpServletRequestBuilder request(int client, long deviceId) {
        return switch (client % 4) {
            case 0 -> withdrawal(PASSWORD);
            case 1 -> device();
            case 2 -> put("/api/settings").contentType(MediaType.APPLICATION_JSON).content(
                "{\"briefingEnabled\":true,\"briefingTime\":\"09:00\",\"suggestionEnabled\":true}");
            default -> post("/api/tasks").header("Device-Id", deviceId).header("Idempotency-Key", UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content("{\"request\":\"안녕\"}");
        };
    }

    // innodb_metrics는 root만 읽을 수 있음
    private static long deadlocks() throws SQLException {
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             ResultSet result = root.createStatement().executeQuery(
                 "SELECT `COUNT` FROM information_schema.innodb_metrics WHERE name = 'lock_deadlocks'")) {
            result.next();
            return result.getLong(1);
        }
    }

    private void assertRejected() throws Exception {
        for (MockHttpServletRequestBuilder request : List.of(get("/api/settings"), device(), withdrawal(PASSWORD))) {
            send(request, token).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));
        }
    }

    // 모든 테이블에 한 행씩. 작업의 ID와 모델 호출 번호는 찾기 쉽게 사용자 ID와 같은 값
    private void insertEverything(long id) {
        for (String sql : List.of(
            "INSERT INTO devices (id, user_id, install_id, created_at, updated_at) VALUES (?1, ?1, UUID(), NOW(6), NOW(6))",
            """
            INSERT INTO tasks (id, user_id, device_id, type, source, status, created_at, updated_at)
            VALUES (?1, ?1, ?1, 'CHAT', 'USER', 'AWAITING_APPROVAL', NOW(6), NOW(6))
            """,
            """
            INSERT INTO task_messages (user_id, task_id, role, type, content, created_at)
            VALUES (?1, ?1, 'USER', 'TEXT', '안녕', NOW(6))
            """,
            """
            INSERT INTO site_permissions (id, user_id, site_origin, status, allowed_at, created_at, updated_at)
            VALUES (?1, ?1, 'https://example.com', 'ALLOWED', NOW(6), NOW(6), NOW(6))
            """,
            """
            INSERT INTO planned_actions (id, task_id, site_permission_id, plan_version, target_url, title, input_values,
                                         status, created_at)
            VALUES (?1, ?1, ?1, 1, 'https://example.com/apply', '신청', '{}', 'APPROVED', NOW(6))
            """,
            """
            INSERT INTO browser_commands (task_id, planned_action_id, command_no, type, is_write, payload, status,
                                          expires_at, created_at)
            VALUES (?1, ?1, 1, 'CLICK', TRUE, '{}', 'SENT', NOW(6), NOW(6))
            """,
            """
            INSERT INTO watches (user_id, url, url_hash, status, created_at, updated_at)
            VALUES (?1, 'https://example.com', REPEAT('a', 64), 'ACTIVE', NOW(6), NOW(6))
            """,
            """
            INSERT INTO command_receipts (user_id, request_key, command_type, request_hash, created_at)
            VALUES (?1, 'key', 'MESSAGE', REPEAT('a', 64), NOW(6))
            """,
            """
            INSERT INTO schedules (user_id, request, cron, next_run_at, created_at, updated_at)
            VALUES (?1, '알려 줘', '0 0 9 * * *', NOW(6), NOW(6), NOW(6))
            """,
            """
            INSERT INTO llm_usage_logs (task_id, call_no, model, status, reserved_cost, budget_month, created_at, updated_at)
            VALUES (?1, ?1, 'fake', 'DONE', 0, '2027-01', NOW(6), NOW(6))
            """)) {
            jdbcTemplate.update(sql.replace("?1", String.valueOf(id)));
        }
    }

    private long rows(String table, long id) {
        return count("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?", id);
    }

    private long count(String sql, long id) {
        return jdbcTemplate.queryForObject(sql, Long.class, id);
    }

    private long signUp(String newEmail) throws Exception {
        return ((Number) JsonPath.read(auth("signup", newEmail).andExpect(status().isCreated())
            .andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }

    private String logIn(String address) throws Exception {
        return JsonPath.read(auth("login", address).andExpect(status().isOk())
            .andReturn().getResponse().getContentAsString(), "$.accessToken");
    }

    private ResultActions auth(String path, String address) throws Exception {
        return mockMvc.perform(post("/api/auth/" + path).contentType(MediaType.APPLICATION_JSON)
            .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(address, PASSWORD)));
    }

    private ResultActions withdraw(String password) throws Exception {
        return send(withdrawal(password), token);
    }

    private static MockHttpServletRequestBuilder withdrawal(String password) {
        return post("/api/users/me/withdraw").contentType(MediaType.APPLICATION_JSON)
            .content("{\"password\":\"%s\"}".formatted(password));
    }

    private static MockHttpServletRequestBuilder device() {
        return put("/api/devices").contentType(MediaType.APPLICATION_JSON)
            .content("{\"installId\":\"%s\"}".formatted(UUID.randomUUID()));
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String accessToken) throws Exception {
        return mockMvc.perform(request.header("Authorization", "Bearer " + accessToken));
    }
}
