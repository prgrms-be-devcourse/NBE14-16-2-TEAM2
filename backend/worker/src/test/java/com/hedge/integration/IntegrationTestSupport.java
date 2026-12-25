package com.hedge.integration;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.jdbc.AutodetectJdbcCustomization;
import com.hedge.browser.command.BrowserCommandService;
import com.hedge.browser.command.SitePermissionAnswerService;
import com.hedge.browser.permission.SitePermissionService;
import com.hedge.browser.permission.SiteRevocationService;
import com.hedge.task.Conversation;
import com.hedge.task.ConversationService;
import com.hedge.task.EventOutcome;
import com.hedge.task.TaskRunService;
import com.hedge.task.TaskService;
import com.hedge.task.TaskStateService;
import com.hedge.task.approval.ApprovalService;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import com.hedge.worker.AgentRunner;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

/**
 * HEDGEV2-17, 18, 19, 21의 실제 구현과 A의 ChatAgentLoop, FakeChatModel을 모두 연결. 대신하는 것은 폰뿐임.
 * 큐에 등록된 실행은 순서를 정할 수 있게 테스트가 직접 꺼내 실행함. 폰이 여는 사이트는 연습용 사이트로 설정함.
 */
@SpringBootTest(properties = {
    "db-scheduler.enabled=false", "hedge.site-policy.practice-origins=" + PracticePhone.SITE
})
@ActiveProfiles("local") // 연습용 사이트는 local에서만 인정함
@Import(IntegrationTestSupport.QueueConfig.class)
abstract class IntegrationTestSupport {

    // 화면의 글, 제목, 항목, 제출 대상이나 주소의 경로가 하나라도 남은 결과. JSON의 null은 SQL의 NULL이 아님
    static final String HAS_SCREEN = """
         (JSON_TYPE(c.result -> '$.result.screen.text') <> 'NULL'
          OR JSON_TYPE(c.result -> '$.result.screen.title') <> 'NULL'
          OR JSON_LENGTH(c.result -> '$.result.items') > 0
          OR JSON_LENGTH(c.result -> '$.result.submissionTargets') > 0
          OR c.result ->> '$.result.screen.url' REGEXP '^https?://[^/]+/')
        """;

    // 이 패키지의 테스트 클래스가 함께 사용. 컨테이너는 Testcontainers가 테스트 프로세스와 함께 정리
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    static {
        MYSQL.start();
    }

    @TestConfiguration
    static class QueueConfig {

        // 등록만 하고 실행하지 않는 큐. api의 QueueClientConfig와 같은 설정
        @Bean
        SchedulerClient schedulerClient(DataSource dataSource) {
            DataSource transactional = new TransactionAwareDataSourceProxy(dataSource);
            return SchedulerClient.Builder.create(transactional)
                .jdbcCustomization(new AutodetectJdbcCustomization(transactional, true))
                .build();
        }
    }

    @Autowired
    TaskService taskService;
    @Autowired
    TaskStateService taskStateService;
    @Autowired
    ConversationService conversationService;
    @Autowired
    ApprovalService approvalService;
    @Autowired
    BrowserCommandService commandService;
    @Autowired
    SitePermissionAnswerService answerService;
    @Autowired
    SitePermissionService permissionService;
    @Autowired
    SiteRevocationService revocationService;
    @Autowired
    AgentRunner agentRunner;
    @Autowired
    TaskRunService taskRunService;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @MockitoSpyBean
    TaskQueue taskQueue;

    private final Set<Long> userIds = new HashSet<>(Set.of(0L)); // 이 테스트가 만든 사용자. 0은 빈 IN을 피하려고 넣음

    // 어떤 경로로 끝났든 같음 (계약 03: 결과 화면은 작업 종료 후 삭제)
    @AfterEach
    void endedTasksKeepNoScreen() {
        assertThat(jdbcClient.sql("""
            SELECT CONCAT(t.status, ' ', c.type) FROM browser_commands c JOIN tasks t ON t.id = c.task_id
            WHERE t.user_id IN (:userIds) AND t.status IN ('COMPLETED', 'REJECTED', 'CANCELED', 'EXPIRED', 'FAILED') AND
            """ + HAS_SCREEN).param("userIds", userIds).query(String.class).list()).isEmpty();
    }

    PracticePhone newPhone() {
        String email = UUID.randomUUID() + "@hedge.test";
        jdbcClient.sql("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).param(email).update();
        long userId = number("SELECT id FROM users WHERE email = ?", email);
        return newPhone(userId);
    }

    PracticePhone newPhone(long userId) {
        userIds.add(userId);
        String installId = UUID.randomUUID().toString();
        jdbcClient.sql("""
            INSERT INTO devices (user_id, install_id, created_at, updated_at)
            VALUES (?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(userId, installId).update();
        return new PracticePhone(commandService, userId, number("SELECT id FROM devices WHERE install_id = ?", installId));
    }

    long request(PracticePhone phone) {
        return taskService.create(
            phone.userId, phone.deviceId, PracticePhone.FORM + " 에서 신청해 줘. 이름: 김민수").taskId();
    }

    // 큐에 등록된 실행
    List<TaskRun> queued(long taskId) {
        return jdbcClient.sql("SELECT task_instance FROM scheduled_tasks WHERE task_instance LIKE ? ORDER BY task_instance")
            .param(taskId + ":%").query(String.class).list().stream().map(TaskRun::parse).toList();
    }

    TaskRun takeQueued(long taskId) {
        List<TaskRun> runs = queued(taskId);
        assertThat(runs).hasSize(1);
        jdbcClient.sql("DELETE FROM scheduled_tasks WHERE task_instance = ?").param(runs.getFirst().jobId()).update();
        return runs.getFirst();
    }

    // 루프와 폰이 더 할 일이 없을 때까지 번갈아 실행
    void drive(PracticePhone phone, long taskId) {
        for (int i = 0; i < 40; i++) {
            if (!queued(taskId).isEmpty()) {
                agentRunner.run(takeQueued(taskId));
            } else if (!phone.step()) {
                return;
            }
        }
        throw new AssertionError("Task never settled: " + taskId);
    }

    void allowSite(long userId) {
        assertThat(transactionTemplate.<Boolean>execute(status -> permissionService.allow(userId, PracticePhone.SITE)))
            .isTrue();
    }

    long siteId(long userId) {
        return number("SELECT id FROM site_permissions WHERE user_id = ?", userId);
    }

    // 승인 카드를 받은 작업
    long requestUntilPlan(PracticePhone phone) {
        long taskId = request(phone);
        drive(phone, taskId);
        assertThat(status(taskId)).isEqualTo("AWAITING_APPROVAL");
        return taskId;
    }

    void approve(PracticePhone phone, long taskId, int planVersion) {
        approvalService.approve(phone.userId, phone.deviceId, taskId, planVersion);
    }

    EventOutcome answer(PracticePhone phone, long taskId, String option) {
        return answerService.answer(phone.userId, phone.deviceId, taskId, pendingMessageId(taskId), option);
    }

    long pendingMessageId(long taskId) {
        return number("SELECT pending_message_id FROM tasks WHERE id = ?", taskId);
    }

    Conversation conversation(PracticePhone phone) {
        return conversationService.find(phone.userId, null, null, 50);
    }

    String status(long taskId) {
        return text("SELECT status FROM tasks WHERE id = ?", taskId);
    }

    boolean needsReconciliation(long taskId) {
        return number("SELECT reconciliation_required FROM tasks WHERE id = ?", taskId) == 1;
    }

    // "종류 상태 오류" 순서
    List<String> commands(long taskId) {
        return jdbcClient.sql("""
            SELECT CONCAT(type, ' ', status, ' ', COALESCE(error_code, '-')) FROM browser_commands
            WHERE task_id = ? ORDER BY command_no
            """).param(taskId).query(String.class).list();
    }

    // 버전 순서
    List<String> plans(long taskId) {
        return jdbcClient.sql("SELECT status FROM planned_actions WHERE task_id = ? ORDER BY plan_version")
            .param(taskId).query(String.class).list();
    }

    long number(String sql, Object param) {
        return jdbcClient.sql(sql).param(param).query(Long.class).single();
    }

    String text(String sql, Object param) {
        return jdbcClient.sql(sql).param(param).query(String.class).single();
    }

    // 동시에 시작. 하나라도 예외면 그대로 던짐
    static <T> List<T> together(List<Callable<T>> actions) throws Exception {
        CyclicBarrier start = new CyclicBarrier(actions.size());
        try (ExecutorService executor = Executors.newFixedThreadPool(actions.size())) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> action : actions) {
                futures.add(executor.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return action.call();
                }));
            }
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
