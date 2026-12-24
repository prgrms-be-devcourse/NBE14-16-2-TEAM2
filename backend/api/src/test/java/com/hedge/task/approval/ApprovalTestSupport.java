package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.hedge.agent.tool.AskCall;
import com.hedge.task.approval.ApprovalBrowser.Item;
import com.hedge.task.approval.ApprovalBrowser.Screen;
import com.hedge.task.approval.ApprovalBrowser.Target;
import com.hedge.task.approval.PlanProposalService.Proposal;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// 배포 환경과 같은 기본 프로필. 사용자 1번의 기기 11, 12번과 사용자 2번의 기기 21번이 있고, 작업 35번은 기기 11번에 지정됨
@SpringBootTest
@AutoConfigureMockMvc
abstract class ApprovalTestSupport {

    // 이 패키지의 테스트가 함께 사용. 끝나면 Testcontainers가 지움. 메모리에 저장해 빨리 켜짐
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withTmpFs(Map.of("/var/lib/mysql", "rw"))
        // hedge-common.yml의 접속 설정과 같게 함. 없으면 저장한 시각이 컴퓨터의 시간대만큼 어긋남
        .withUrlParam("connectionTimeZone", "UTC").withUrlParam("forceConnectionTimeZoneToSession", "true");

    static {
        MYSQL.start();
        // 잠금을 기다리는 트랜잭션을 조회할 권한
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             Statement statement = root.createStatement()) {
            statement.execute("GRANT PROCESS ON *.* TO '" + MYSQL.getUsername() + "'@'%'");
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    static final long USER = 1;
    static final long DEVICE = 11;
    static final long TASK = 35;
    static final long PERMISSION = 51;
    static final String SITE = "https://example.com";
    static final String FORM = SITE + "/meetup/apply";
    static final Target SUBMIT = new Target(3, FORM, "POST", "백엔드 모임 신청");
    static final List<Item> ITEMS = List.of(
        new Item(1, "입력칸", "이름"), new Item(2, "선택", "참석 날짜"), new Item(3, "버튼", "신청하기"), new Item(4, "링크", "목록"));
    static final JsonNode FIXTURES = readFixtures();
    static final AskCall PLAN = JsonMapper.builder().build().treeToValue(
        FIXTURES.at("/workerCases/askPlanCall"), AskCall.class);

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    TransactionTemplate transaction;

    @Autowired
    PlanProposalService proposals;

    @BeforeEach
    void resetData() {
        for (String table : List.of("browser_commands", "planned_actions", "task_messages", "site_permissions", "tasks",
            "devices", "users", "scheduled_tasks")) {
            jdbc.update("DELETE FROM " + table);
        }
        jdbc.update("""
            INSERT INTO users (id, email, password_hash, created_at, updated_at) VALUES
            (1, 'a@hedge.test', '!', NOW(6), NOW(6)), (2, 'b@hedge.test', '!', NOW(6), NOW(6))
            """);
        jdbc.update("""
            INSERT INTO devices (id, user_id, install_id, created_at, updated_at) VALUES
            (11, 1, UUID(), NOW(6), NOW(6)), (12, 1, UUID(), NOW(6), NOW(6)), (21, 2, UUID(), NOW(6), NOW(6))
            """);
        jdbc.update("""
            INSERT INTO site_permissions (id, user_id, site_origin, status, allowed_at, created_at, updated_at)
            VALUES (51, 1, ?, 'ALLOWED', NOW(6), NOW(6), NOW(6))
            """, SITE);
        insertTask(TASK);
    }

    void insertTask(long id) {
        jdbc.update("""
            INSERT INTO tasks (id, user_id, device_id, type, source, status, created_at, updated_at)
            VALUES (?, 1, 11, 'CHAT', 'USER', 'PLANNING', NOW(6), NOW(6))
            """, id);
    }

    static Screen form(Target... targets) {
        return new Screen(502, FORM, false, false, List.of(targets), ITEMS);
    }

    Proposal propose(long taskId, AskCall plan) {
        return transaction.execute(status -> proposals.propose(taskId, version(taskId), plan));
    }

    ResultActions approve(int planVersion) throws Exception {
        return approve(USER, DEVICE, TASK, planVersion);
    }

    ResultActions approve(long userId, long deviceId, long taskId, int planVersion) throws Exception {
        return send(userId, deviceId, taskId,
            "{\"decision\":\"APPROVE\",\"planVersion\":%d,\"reason\":null}".formatted(planVersion));
    }

    ResultActions send(long userId, long deviceId, long taskId, String body) throws Exception {
        return mockMvc.perform(post("/api/tasks/{id}/approval", taskId)
            .with(authentication(UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of())))
            .header("Device-Id", deviceId).header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    long version(long taskId) {
        return number("SELECT version FROM tasks WHERE id = ?", taskId);
    }

    String taskStatus(long taskId) {
        return jdbc.queryForObject("SELECT status FROM tasks WHERE id = ?", String.class, taskId);
    }

    List<String> planStatuses(long taskId) {
        return jdbc.queryForList(
            "SELECT status FROM planned_actions WHERE task_id = ? ORDER BY plan_version", String.class, taskId);
    }

    long number(String sql, Object... args) {
        return jdbc.queryForObject(sql, Long.class, args);
    }

    long queued() {
        return number("SELECT COUNT(*) FROM scheduled_tasks");
    }

    // 승인되지 않았고 큐에도 없음
    void assertNotApproved() {
        assertThat(number("SELECT COUNT(*) FROM planned_actions WHERE status = 'APPROVED' OR approved_at IS NOT NULL"))
            .isZero();
        assertThat(number("SELECT COUNT(*) FROM tasks WHERE status = 'APPROVED'")).isZero();
        assertThat(queued()).isZero();
    }

    private static JsonNode readFixtures() {
        try {
            return JsonMapper.builder().build()
                .readTree(Files.readString(Path.of("../../docs/contracts/fixtures.json")));
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
