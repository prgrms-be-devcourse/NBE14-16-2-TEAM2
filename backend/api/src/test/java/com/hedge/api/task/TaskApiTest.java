package com.hedge.api.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalStateException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.task.TaskService;
import com.hedge.task.queue.TaskQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 배포 환경과 같은 기본 프로필. 보안 설정은 그대로 두고 로그인한 사용자만 테스트에서 넣음
@Testcontainers
@SpringBootTest
@AutoConfigureMockMvc
class TaskApiTest {

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    MockMvc mockMvc;

    @Autowired
    JdbcClient jdbcClient;

    @Autowired
    TaskService taskService;

    @MockitoSpyBean
    TaskQueue taskQueue;

    long userId;
    long deviceId;

    @BeforeEach
    void createOwner() {
        userId = newUser();
        deviceId = newDevice(userId);
    }

    // ───── 새 요청 ─────

    @Test
    @DisplayName("요청을 접수하면 202와 RECEIVED. 작업, 사용자의 메시지, 큐가 함께 저장됨")
    void acceptsRequest() throws Exception {
        create("{\"request\":\"  금요일 백엔드 모임 신청해 줘 \\n\"}")
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.length()").value(2))
            .andExpect(jsonPath("$.taskId").isNumber())
            .andExpect(jsonPath("$.status").value("RECEIVED"));

        long taskId = number("SELECT id FROM tasks WHERE user_id = ?", userId);
        assertThat(number("""
            SELECT COUNT(*) FROM tasks t JOIN task_messages m ON m.task_id = t.id AND m.user_id = t.user_id
            WHERE t.id = ? AND t.device_id = ? AND t.original_request = '금요일 백엔드 모임 신청해 줘'
              AND m.role = 'USER' AND m.type = 'TEXT' AND m.content = t.original_request AND m.payload IS NULL
            """, taskId, deviceId)).isEqualTo(1);
        assertThat(number(
            "SELECT COUNT(*) FROM scheduled_tasks WHERE task_name = 'agent-run' AND task_instance = ?", taskId + ":0"))
            .isEqualTo(1);
    }

    @Test
    @DisplayName("공백을 빼고 1~1000자가 아니면 필드 이유와 함께 400")
    void rejectsInvalidRequest() throws Exception {
        for (String body : List.of("{}", "{\"request\":\"  \"}", "{\"request\":\"%s\"}".formatted("가".repeat(1001)))) {
            create(body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"))
                .andExpect(jsonPath("$.errors[0].field").value("request"));
        }
        create("{\"request\":\" %s \"}".formatted("가".repeat(1000))).andExpect(status().isAccepted());
        assertThat(tasks()).isEqualTo(1);
    }

    @Test
    @DisplayName("필수 헤더가 없거나 형식이 틀리면 400")
    void rejectsInvalidHeaders() throws Exception {
        String body = "{\"request\":\"요청\"}";
        for (MockHttpServletRequestBuilder request : List.of(
            post("/api/tasks").header("Device-Id", deviceId),
            post("/api/tasks").header("Idempotency-Key", "key"),
            post("/api/tasks").header("Device-Id", "phone").header("Idempotency-Key", "key"),
            post("/api/tasks").header("Device-Id", deviceId).header("Idempotency-Key", "a b"),
            post("/api/tasks").header("Device-Id", deviceId).header("Idempotency-Key", "k".repeat(65)))) {
            mockMvc.perform(request.with(login(userId)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        assertThat(tasks()).isZero();
    }

    @Test
    @DisplayName("없는 기기와 다른 사용자의 기기는 똑같이 DEVICE_NOT_REGISTERED")
    void rejectsOthersDevice() throws Exception {
        long othersDevice = newDevice(newUser());
        for (long device : List.of(othersDevice, 999_999L)) {
            deviceId = device;
            create("{\"request\":\"요청\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DEVICE_NOT_REGISTERED"));
        }
        assertThat(tasks()).isZero();
    }

    @Test
    @DisplayName("로그인하지 않으면 401")
    void rejectsAnonymous() throws Exception {
        mockMvc.perform(post("/api/tasks")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/messages")).andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.code").value("COMMON_UNAUTHORIZED"));
    }

    @Test
    @DisplayName("큐에 등록한 뒤 실패해도 작업, 메시지, 큐가 모두 취소됨")
    void rollsBackEverything() {
        long queuedBefore = number("SELECT COUNT(*) FROM scheduled_tasks");
        doAnswer(invocation -> {
            invocation.callRealMethod();
            assertThat(number("SELECT COUNT(*) FROM scheduled_tasks")).isEqualTo(queuedBefore + 1);
            throw new IllegalStateException("등록 직후 실패");
        }).when(AopTestUtils.<TaskQueue>getUltimateTargetObject(taskQueue)).enqueue(any());

        assertThatIllegalStateException().isThrownBy(() -> taskService.create(userId, deviceId, "요청"));

        assertThat(tasks()).isZero();
        assertThat(number("SELECT COUNT(*) FROM task_messages WHERE user_id = ?", userId)).isZero();
        assertThat(number("SELECT COUNT(*) FROM scheduled_tasks")).isEqualTo(queuedBefore);
    }

    @Test
    @DisplayName("한 사용자가 동시에 요청해도 교착 없이 모두 접수")
    void acceptsConcurrently() throws Exception {
        Callable<Long> create = () -> taskService.create(userId, deviceId, "요청").taskId();
        List<Long> taskIds = new ArrayList<>();
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            for (Future<Long> result : executor.invokeAll(Stream.generate(() -> create).limit(24).toList())) {
                taskIds.add(result.get());
            }
        }
        assertThat(taskIds).doesNotHaveDuplicates().hasSize(24);
    }

    // ───── 대화 조회 ─────

    @Test
    @DisplayName("명세 예시와 같은 모양. 시각은 한국 시간 초 단위이고 없는 값은 null로 보냄")
    void matchesSpecification() throws Exception {
        long taskId = newTask(userId, "PLANNING");
        long messageId = newMessage(userId, taskId, "TEXT", "금요일 백엔드 모임 신청해 줘", null);

        find("").andExpect(status().isOk()).andExpect(content().json("""
            {
              "hasMore": false,
              "messages": [{
                "id": %d, "taskId": %d, "role": "AGENT", "type": "TEXT",
                "content": "금요일 백엔드 모임 신청해 줘", "payload": null, "createdAt": "2027-01-05T09:00:00+09:00"
              }],
              "activeTasks": [{
                "taskId": %d, "status": "PLANNING", "planVersion": null, "pendingMessageId": null,
                "expiresAt": null, "reconciliationRequired": false
              }]
            }
            """.formatted(messageId, taskId, taskId), JsonCompareMode.STRICT));
    }

    @Test
    @DisplayName("항상 오래된 순서. before와 after는 그 방향으로 가까운 것부터 limit개이고 hasMore도 그 방향 기준")
    void paginates() throws Exception {
        long taskId = newTask(userId, "COMPLETED");
        List<Integer> ids = IntStream.range(0, 5)
            .mapToObj(i -> (int) newMessage(userId, taskId, "TEXT", "메시지 " + i, null)).toList();

        expectPage("?limit=2", true, ids.subList(3, 5));
        expectPage("?limit=5", false, ids);
        expectPage("?limit=2&before=" + ids.get(3), true, ids.subList(1, 3));
        expectPage("?limit=2&before=" + ids.get(2), false, ids.subList(0, 2));
        expectPage("?limit=2&after=" + ids.get(0), true, ids.subList(1, 3));
        expectPage("?limit=2&after=" + ids.get(2), false, ids.subList(3, 5));
        expectPage("?after=" + ids.get(4), false, List.of());
    }

    @Test
    @DisplayName("before와 after를 함께 보내거나 limit이 1~100이 아니면 400")
    void rejectsInvalidQuery() throws Exception {
        for (String query : List.of("?before=1&after=1", "?limit=0", "?limit=101", "?limit=many", "?after=first")) {
            find(query).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        find("?limit=100").andExpect(status().isOk());
    }

    @Test
    @DisplayName("다른 사용자의 메시지와 작업은 보이지 않음")
    void hidesOthers() throws Exception {
        long other = newUser();
        newMessage(other, newTask(other, "PLANNING"), "TEXT", "비밀", null);

        find("?after=0").andExpect(status().isOk())
            .andExpect(jsonPath("$.messages").isEmpty())
            .andExpect(jsonPath("$.activeTasks").isEmpty());
    }

    @Test
    @DisplayName("activeTasks에는 끝나지 않은 작업과 반영 여부를 확인하는 취소 작업만 있음")
    void listsActiveTasks() throws Exception {
        for (String ended : List.of("COMPLETED", "REJECTED", "CANCELED", "EXPIRED", "FAILED")) {
            newTask(userId, ended);
        }
        long waiting = newTask(userId, "AWAITING_APPROVAL");
        long checking = newTask(userId, "CANCELED");
        jdbcClient.sql("UPDATE tasks SET reconciliation_required = TRUE WHERE id = ?").param(checking).update();
        newPlan(waiting, 1, "SUPERSEDED");
        newPlan(waiting, 2, "PENDING");

        find("").andExpect(jsonPath("$.activeTasks[*].taskId", Matchers.contains((int) waiting, (int) checking)))
            .andExpect(jsonPath("$.activeTasks[0].planVersion").value(2))
            .andExpect(jsonPath("$.activeTasks[1].status").value("CANCELED"))
            .andExpect(jsonPath("$.activeTasks[1].reconciliationRequired").value(true));
    }

    @Test
    @DisplayName("카드의 payload에서 서버 내부 항목은 빼고 보냄")
    void hidesInternalPayload() throws Exception {
        long taskId = newTask(userId, "AWAITING_APPROVAL");
        newMessage(userId, taskId, "PLAN", "이렇게 신청할까요?", """
            {"planVersion": 1, "siteOrigin": "https://example.com", "targetUrl": "https://example.com/meetup/apply",
             "title": "백엔드 모임 신청", "fields": [{"label": "이름", "value": "김민수"}], "reason": null,
             "target": "백엔드 모임 신청", "snapshot": {"actionUrl": "https://example.com/secret"}}
            """);

        find("").andExpect(jsonPath("$.messages[0].payload").value(Matchers.aMapWithSize(7)))
            .andExpect(jsonPath("$.messages[0].payload.snapshot").doesNotExist())
            .andExpect(jsonPath("$.messages[0].payload.fields[0].label").value("이름"))
            .andExpect(content().string(Matchers.containsString("\"reason\":null")));
    }

    private ResultActions create(String body) throws Exception {
        return mockMvc.perform(post("/api/tasks").with(login(userId))
            .header("Device-Id", deviceId).header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions find(String query) throws Exception {
        return mockMvc.perform(get("/api/messages" + query).with(login(userId)));
    }

    private void expectPage(String query, boolean hasMore, List<Integer> ids) throws Exception {
        find(query).andExpect(status().isOk())
            .andExpect(jsonPath("$.hasMore").value(hasMore))
            .andExpect(jsonPath("$.messages[*].id").value(Matchers.equalTo(ids)));
    }

    private static RequestPostProcessor login(long userId) {
        return authentication(UsernamePasswordAuthenticationToken.authenticated(userId, null, List.of()));
    }

    private long tasks() {
        return number("SELECT COUNT(*) FROM tasks WHERE user_id = ?", userId);
    }

    private long number(String sql, Object... params) {
        return jdbcClient.sql(sql).params(params).query(Long.class).single();
    }

    private long newUser() {
        String email = UUID.randomUUID() + "@hedge.test";
        jdbcClient.sql("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).param(email).update();
        return number("SELECT id FROM users WHERE email = ?", email);
    }

    private long newDevice(long owner) {
        jdbcClient.sql("""
            INSERT INTO devices (user_id, install_id, created_at, updated_at)
            VALUES (?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(owner, UUID.randomUUID().toString()).update();
        return number("SELECT MAX(id) FROM devices WHERE user_id = ?", owner);
    }

    private long newTask(long owner, String status) {
        jdbcClient.sql("""
            INSERT INTO tasks (user_id, type, source, status, original_request, created_at, updated_at)
            VALUES (?, 'CHAT', 'USER', ?, '요청', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(owner, status).update();
        return number("SELECT MAX(id) FROM tasks WHERE user_id = ?", owner);
    }

    private long newMessage(long owner, long taskId, String type, String content, String payload) {
        jdbcClient.sql("""
            INSERT INTO task_messages (user_id, task_id, role, type, content, payload, created_at)
            VALUES (?, ?, 'AGENT', ?, ?, ?, '2027-01-05 00:00:00.987654')
            """).params(owner, taskId, type, content, payload).update();
        return number("SELECT MAX(id) FROM task_messages WHERE user_id = ?", owner);
    }

    private void newPlan(long taskId, int version, String status) {
        jdbcClient.sql("""
            INSERT IGNORE INTO site_permissions (user_id, site_origin, status, allowed_at, created_at, updated_at)
            VALUES (?, 'https://example.com', 'ALLOWED', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).param(userId).update();
        jdbcClient.sql("""
            INSERT INTO planned_actions
                (task_id, site_permission_id, plan_version, target_url, title, input_values, status, created_at)
            SELECT ?, id, ?, 'https://example.com', '신청', '[]', ?, UTC_TIMESTAMP(6)
            FROM site_permissions WHERE user_id = ?
            """).params(taskId, version, status, userId).update();
    }
}
