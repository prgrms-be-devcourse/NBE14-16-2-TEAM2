package com.hedge.worker;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.jdbc.AutodetectJdbcCustomization;
import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.tool.AskCall;
import com.hedge.task.CardAnswerService;
import com.hedge.task.ConversationService;
import com.hedge.task.PhoneCommandIssuer;
import com.hedge.task.TaskDetail;
import com.hedge.task.TaskRunService;
import com.hedge.task.TaskService;
import com.hedge.task.approval.ApprovalBrowser;
import com.hedge.task.approval.ApprovalService;
import com.hedge.task.queue.TaskRun;
import com.hedge.worker.TaskFixtures.Owner;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;

// 사용자의 답을 기다리는 작업. 큐에는 등록만 하고 테스트가 직접 실행하며, 폰의 화면과 제출 여부만 테스트가 정함
@SpringBootTest(properties = "db-scheduler.enabled=false")
@Import(WaitingTaskTestSupport.Config.class)
abstract class WaitingTaskTestSupport {

    static final String ORIGIN = "https://example.com";
    static final AskCall QUESTION = AskCall.question("언제로 할까요?", List.of("1월 10일", "1월 11일"));
    static final AskCall PLAN = AskCall.plan(
        "이렇게 신청할까요?", "백엔드 모임 신청", List.of(new AskCall.Field("이름", "김민수")), "백엔드 모임 신청", 3, null);

    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4").withTmpFs(Map.of("/var/lib/mysql", "rw"));

    static {
        MYSQL.start();
    }

    @Autowired
    TaskService taskService;
    @Autowired
    TaskRunService taskRunService;
    @Autowired
    CardAnswerService cardAnswerService;
    @Autowired
    ApprovalService approvalService;
    @Autowired
    ConversationService conversationService;
    @Autowired
    TransactionTemplate transactionTemplate;
    @Autowired
    JdbcClient jdbcClient;
    @Autowired
    FakeBrowser browser;

    TaskFixtures fixtures;
    Owner owner;
    long taskId;

    @BeforeEach
    void createTask() {
        browser.screen = TaskFixtures.form(ORIGIN + "/meetup/apply", "백엔드 모임 신청", "이름");
        browser.submitted = false;
        fixtures = new TaskFixtures(jdbcClient);
        owner = fixtures.newOwner();
        fixtures.allowSite(owner.userId(), ORIGIN);
        newTask();
    }

    void newTask() {
        taskId = taskService.create(owner.userId(), owner.deviceId(), "백엔드 모임 신청해 줘").taskId();
    }

    // 큐에 등록된 마지막 실행을 워커처럼 처리하고, 루프가 받은 입력을 돌려줌
    LoopInput run(LoopResult result) {
        TaskRun run = new TaskRun(taskId, fixtures.version(taskId));
        LoopInput input = taskRunService.start(run).orElseThrow();
        if (!taskRunService.apply(run, result)) {
            throw new AssertionError("Result discarded: " + run.jobId());
        }
        return input;
    }

    // 카드를 저장하고 그 번호를 돌려줌
    long ask(AskCall call) {
        run(new AskUser(call));
        return detail().messages().getLast().id();
    }

    void answer(long messageId, String optionId, String text) {
        cardAnswerService.answer(owner.userId(), owner.deviceId(), taskId, messageId, optionId, text);
    }

    void approve() {
        approvalService.approve(owner.userId(), owner.deviceId(), taskId, detail().planVersion());
    }

    TaskDetail detail() {
        return conversationService.findTask(owner.userId(), taskId, null);
    }

    List<String> planStatuses() {
        return jdbcClient.sql("SELECT status FROM planned_actions WHERE task_id = ? ORDER BY plan_version")
            .param(taskId).query(String.class).list();
    }

    static class FakeBrowser implements ApprovalBrowser {

        Screen screen;
        boolean submitted;

        @Override
        public Optional<Screen> findLatestScreen(long taskId, long deviceId) {
            return Optional.ofNullable(screen);
        }

        @Override
        public boolean mayHaveSubmitted(long taskId) {
            return submitted;
        }

        @Override
        public Outcome findOutcome(long planId) {
            return Outcome.UNKNOWN;
        }
    }

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        FakeBrowser fakeBrowser() {
            return new FakeBrowser();
        }

        @Bean
        @Primary
        PhoneCommandIssuer phoneCommandIssuer() {
            return (task, call) -> { };
        }

        // api의 QueueClientConfig와 같은 설정
        @Bean
        SchedulerClient schedulerClient(DataSource dataSource) {
            DataSource transactional = new TransactionAwareDataSourceProxy(dataSource);
            return SchedulerClient.Builder.create(transactional)
                .jdbcCustomization(new AutodetectJdbcCustomization(transactional, true))
                .build();
        }
    }
}
