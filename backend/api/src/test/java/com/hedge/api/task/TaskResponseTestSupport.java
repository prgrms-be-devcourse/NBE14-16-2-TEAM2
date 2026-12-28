package com.hedge.api.task;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.hedge.task.queue.TaskQueue;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.mysql.MySQLContainer;

// 카드의 답과 작업 조회 테스트가 함께 사용. 테스트마다 새 사용자와 기기를 만들어 서로 섞이지 않게 함
@SpringBootTest
@AutoConfigureMockMvc
abstract class TaskResponseTestSupport {

    static final String QUESTION = """
        {"options": [{"id": "1", "label": "1월 10일"}, {"id": "2", "label": "1월 11일"}]}
        """;
    static final String HANDOFF = """
        {"reason": "LOGIN", "siteOrigin": "https://example.com", "options": [{"id": "CONTINUE", "label": "계속"}]}
        """;
    static final String SITE_PERMISSION = """
        {"siteOrigin": "https://example.com", "url": "https://example.com/secret",
         "options": [{"id": "ALLOW", "label": "허용"}, {"id": "DENY", "label": "허용 안 함"}]}
        """;

    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withTmpFs(Map.of("/var/lib/mysql", "rw"));

    static {
        MYSQL.start();
    }

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcClient jdbcClient;

    @MockitoSpyBean
    TaskQueue taskQueue;

    long userId;
    long deviceId;

    @BeforeEach
    void createOwner() {
        userId = newUser();
        deviceId = newDevice(userId);
    }

    ResultActions answer(long taskId, String body) throws Exception {
        return answer(userId, deviceId, taskId, body);
    }

    ResultActions answer(long user, long device, long taskId, String body) throws Exception {
        return mockMvc.perform(post("/api/tasks/{id}/messages", taskId).with(login(user))
            .header("Device-Id", device).header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String option(long messageId, String optionId) {
        return "{\"messageId\":%d,\"optionId\":\"%s\",\"text\":null}".formatted(messageId, optionId);
    }

    static String text(long messageId, String text) {
        return "{\"messageId\":%d,\"optionId\":null,\"text\":\"%s\"}".formatted(messageId, text);
    }

    static RequestPostProcessor login(long userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of()));
    }

    long newUser() {
        String email = UUID.randomUUID() + "@hedge.test";
        jdbcClient.sql("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).param(email).update();
        return number("SELECT id FROM users WHERE email = ?", email);
    }

    long newDevice(long owner) {
        jdbcClient.sql("""
            INSERT INTO devices (user_id, install_id, created_at, updated_at)
            VALUES (?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(owner, UUID.randomUUID().toString()).update();
        return number("SELECT MAX(id) FROM devices WHERE user_id = ?", owner);
    }

    long newTask(String status) {
        jdbcClient.sql("""
            INSERT INTO tasks (user_id, device_id, type, source, status, original_request, created_at, updated_at)
            VALUES (?, ?, 'CHAT', 'USER', ?, '요청', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(userId, deviceId, status).update();
        return number("SELECT MAX(id) FROM tasks WHERE user_id = ?", userId);
    }

    long newMessage(long taskId, String type, String content, String payload) {
        jdbcClient.sql("""
            INSERT INTO task_messages (user_id, task_id, role, type, content, payload, created_at)
            VALUES (?, ?, 'AGENT', ?, ?, ?, '2027-01-05 00:00:00.987654')
            """).params(userId, taskId, type, content, payload).update();
        return number("SELECT MAX(id) FROM task_messages WHERE task_id = ?", taskId);
    }

    // 카드를 보여 주고 24시간 동안 답을 기다리는 상태로 바꿈
    long ask(long taskId, String type, String payload) {
        long cardId = newMessage(taskId, type, "카드", payload);
        jdbcClient.sql("""
            UPDATE tasks SET status = 'AWAITING_INPUT', pending_message_id = ?,
                   expires_at = UTC_TIMESTAMP(6) + INTERVAL 24 HOUR WHERE id = ?
            """).params(cardId, taskId).update();
        return cardId;
    }

    String taskStatus(long taskId) {
        return jdbcClient.sql("SELECT status FROM tasks WHERE id = ?").param(taskId).query(String.class).single();
    }

    List<String> userTexts(long taskId) {
        return jdbcClient.sql("SELECT content FROM task_messages WHERE task_id = ? AND role = 'USER' ORDER BY id")
            .param(taskId).query(String.class).list();
    }

    long queued(long taskId) {
        return number("SELECT COUNT(*) FROM scheduled_tasks WHERE task_name = 'agent-run' AND task_instance LIKE ?",
            taskId + ":%");
    }

    // 테스트 사용자에게 없는 권한이 필요한 SQL. 트리거로 저장을 실패시킬 때 사용
    static void asRoot(String sql) {
        try (Connection root = connectAsRoot(); Statement statement = root.createStatement()) {
            statement.execute(sql);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    // 지금까지 InnoDB가 교착으로 취소한 횟수. 응답만으로는 교착이 없었다고 할 수 없어 DB의 값으로 확인
    static long deadlocks() {
        try (Connection root = connectAsRoot(); Statement statement = root.createStatement();
             ResultSet found = statement.executeQuery("""
                 SELECT `COUNT` FROM information_schema.innodb_metrics
                 WHERE name = 'lock_deadlocks' AND status = 'enabled'
                 """)) {
            found.next();
            return found.getLong(1);
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Connection connectAsRoot() throws SQLException {
        return DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
    }

    long number(String sql, Object... params) {
        return jdbcClient.sql(sql).params(params).query(Long.class).single();
    }
}
