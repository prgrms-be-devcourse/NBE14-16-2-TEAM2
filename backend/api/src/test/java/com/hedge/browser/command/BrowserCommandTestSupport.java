package com.hedge.browser.command;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.agent.tool.ActCall;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 다른 사용자의 접근도 시험하므로 사용자가 고정된 local 프로필을 쓰지 않음
// 사용자 1번의 기기 11, 12번과 사용자 2번의 기기 21번이 있고, 작업 35번은 기기 11번에 지정됨
@SpringBootTest
@AutoConfigureMockMvc
abstract class BrowserCommandTestSupport {

    // 이 패키지의 테스트가 함께 사용. 끝나면 Testcontainers가 지움. 메모리에 저장해 빨리 켜짐
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withTmpFs(Map.of("/var/lib/mysql", "rw"));

    static {
        MYSQL.start();
    }

    static final long USER = 1;
    static final long DEVICE = 11;
    static final long TASK = 35;
    static final long PLAN = 71;
    static final String SITE = "https://example.com";
    static final SubmissionTarget TARGET = new SubmissionTarget(SITE + "/meetup/apply", "POST", "백엔드 모임 신청");
    static final JsonMapper JSON = JsonMapper.builder().build();
    static final JsonNode FIXTURES = readFixtures();

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    BrowserCommandService service;

    @BeforeEach
    void resetData() {
        for (String table : List.of("browser_commands", "planned_actions", "site_permissions", "tasks", "devices",
            "users", "scheduled_tasks")) {
            jdbcTemplate.update("DELETE FROM " + table);
        }
        jdbcTemplate.update("""
            INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES
            (1, 'a@hedge.test', '!', NOW(6), NOW(6)), (2, 'b@hedge.test', '!', NOW(6), NOW(6))
            """);
        jdbcTemplate.update("""
            INSERT INTO devices (id, user_id, install_id, created_at, updated_at) VALUES
            (11, 1, UUID(), NOW(6), NOW(6)), (12, 1, UUID(), NOW(6), NOW(6)), (21, 2, UUID(), NOW(6), NOW(6))
            """);
        jdbcTemplate.update("""
            INSERT INTO site_permissions (id, user_id, site_origin, status, allowed_at, created_at, updated_at)
            VALUES (51, 1, ?, 'ALLOWED', NOW(6), NOW(6), NOW(6))
            """, SITE);
        insertTask(TASK, "PLANNING");
    }

    void insertTask(long id, String status) {
        jdbcTemplate.update("""
            INSERT INTO tasks (id, user_id, device_id, type, source, status, created_at, updated_at)
            VALUES (?, 1, 11, 'CHAT', 'USER', ?, NOW(6), NOW(6))
            """, id, status);
    }

    void insertPlan(long id, int planVersion, String status) {
        jdbcTemplate.update("""
            INSERT INTO planned_actions (id, task_id, site_permission_id, plan_version, target_url, title, input_values,
                                         status, approved_at, created_at)
            VALUES (?, 35, 51, ?, 'https://example.com/meetup/apply', '백엔드 모임 신청', ?, ?,
                    IF(? = 'PENDING', NULL, NOW(6)), NOW(6))
            """, id, planVersion, FIXTURES.at("/cards/PLAN/fields").toString(), status, status);
    }

    void setTask(String status, boolean reconciliationRequired) {
        jdbcTemplate.update("UPDATE tasks SET status = ?, reconciliation_required = ? WHERE id = 35",
            status, reconciliationRequired);
    }

    void expire(long commandId) {
        jdbcTemplate.update("UPDATE browser_commands SET expires_at = NOW(6) - INTERVAL 1 SECOND WHERE id = ?", commandId);
    }

    // 전달할 때의 검사를 시험하려고 저장할 때의 검사를 거치지 않고 넣음
    long insertCommand(long taskId, Long planId, int commandNo, CommandType type, CommandPayload payload) {
        jdbcTemplate.update("""
            INSERT INTO browser_commands (task_id, planned_action_id, command_no, type, is_write, payload, status,
                                          expires_at, created_at)
            VALUES (?, ?, ?, ?, ?, ?, 'PENDING', NOW(6) + INTERVAL 30 SECOND, NOW(6))
            """, taskId, planId, commandNo, type.name(), planId != null, JSON.writeValueAsString(payload));
        return jdbcTemplate.queryForObject("SELECT MAX(id) FROM browser_commands", Long.class);
    }

    long insertRead(long taskId, int commandNo) {
        return insertCommand(taskId, null, commandNo, CommandType.READ, CommandPayload.read(SITE));
    }

    // 신청서 화면을 읽은 명령
    long insertFormScreen(int commandNo) throws Exception {
        return insertScreen(commandNo, fixtureResult(502));
    }

    long insertScreen(int commandNo, String result) throws Exception {
        long id = insertRead(TASK, commandNo);
        claim(DEVICE);
        sendResult(id, result).andExpect(status().isNoContent());
        return id;
    }

    CommandPayload nameInput(int planVersion, long screenCommandId) {
        return CommandPayload.input(SITE, planVersion, screenCommandId, List.of(new ActCall.Input(1, "이름")));
    }

    CommandPayload submit(long screenCommandId, SubmissionTarget target, String... labels) {
        List<ActCall.Input> inputs = IntStream.range(0, labels.length)
            .mapToObj(i -> new ActCall.Input(i + 1, labels[i])).toList();
        return CommandPayload.submit(SITE, 1, screenCommandId, 3, inputs, target);
    }

    ResultActions claim(long deviceId) throws Exception {
        return claimAs(USER, deviceId);
    }

    ResultActions claimAs(long userId, long deviceId) throws Exception {
        return mockMvc.perform(post("/api/browser-commands/claim").with(authentication(user(userId)))
            .header("Device-Id", deviceId));
    }

    ResultActions sendResult(long commandId, String body) throws Exception {
        return sendResultAs(USER, DEVICE, commandId, body);
    }

    ResultActions sendResultAs(long userId, long deviceId, long commandId, String body) throws Exception {
        return mockMvc.perform(post("/api/browser-commands/{id}/result", commandId).with(authentication(user(userId)))
            .header("Device-Id", deviceId).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static UsernamePasswordAuthenticationToken user(long userId) {
        return UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of());
    }

    static String fixtureResult(int commandId) {
        return FIXTURES.at("/commandResults/" + commandId).toString();
    }

    static String negativeResult(String name) {
        return FIXTURES.at("/negativeResults/" + name).toString();
    }

    String commandStatus(long commandId) {
        return jdbcTemplate.queryForObject("SELECT status FROM browser_commands WHERE id = ?", String.class, commandId);
    }

    String storedResult(long commandId) {
        return jdbcTemplate.queryForObject("SELECT result FROM browser_commands WHERE id = ?", String.class, commandId);
    }

    Timestamp sentAt(long commandId) {
        return jdbcTemplate.queryForObject("SELECT sent_at FROM browser_commands WHERE id = ?", Timestamp.class, commandId);
    }

    long queuedJobs() {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM scheduled_tasks", Long.class);
    }

    private static JsonNode readFixtures() {
        try {
            return JSON.readTree(Files.readString(Path.of("../../docs/contracts/fixtures.json")));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
