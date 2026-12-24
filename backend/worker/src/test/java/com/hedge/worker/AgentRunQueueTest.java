package com.hedge.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.agent.loop.AgentLoop;
import com.hedge.agent.loop.LoopInput;
import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.LoopResult.Answered;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ReadCall;
import com.hedge.task.ConversationService;
import com.hedge.task.Conversation;
import com.hedge.task.Conversation.Message;
import com.hedge.task.EventOutcome;
import com.hedge.task.MessageType;
import com.hedge.task.PhoneCommandIssuer;
import com.hedge.task.TaskService;
import com.hedge.task.TaskStateService;
import com.hedge.task.TaskStatus;
import com.hedge.task.approval.ApprovalBrowser;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import com.hedge.worker.TaskFixtures.Owner;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import org.awaitility.Awaitility;
import org.awaitility.core.ThrowingRunnable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 실제 db-scheduler로 실행. 죽은 워커를 빨리 알아내도록 heartbeat만 짧게 바꿈
@Testcontainers
@SpringBootTest(properties = {"db-scheduler.heartbeat-interval=1s", "db-scheduler.polling-interval=200ms"})
class AgentRunQueueTest {

    private static final String ORIGIN = "https://example.com";
    private static final AskCall PLAN = AskCall.plan(
        "이렇게 신청할까요?", "백엔드 모임 신청", List.of(new AskCall.Field("이름", "김민수")), "백엔드 모임 신청", 3,
        "신청 마감 전");

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    TaskService taskService;

    @Autowired
    TaskStateService taskStateService;

    @Autowired
    ConversationService conversationService;

    @Autowired
    TaskQueue taskQueue;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    JdbcClient jdbcClient;

    @Autowired
    ScriptedLoop loop;

    @Autowired
    FixedBrowser browser;

    TaskFixtures fixtures;
    Owner owner;

    @BeforeEach
    void createOwner() {
        fixtures = new TaskFixtures(jdbcClient);
        owner = fixtures.newOwner();
    }

    @Test
    @DisplayName("요청을 저장하면 워커가 처리해 대화에서 답을 볼 수 있고 큐에서 지워짐")
    void answersRequest() {
        long taskId = create("오늘 날씨", input -> new Answered("맑아요."));

        eventually(() -> assertThat(fixtures.queued(taskId)).isZero());

        assertThat(fixtures.status(taskId)).isEqualTo("COMPLETED");
        assertThat(conversationService.find(owner.userId(), null, null, 30).messages())
            .extracting(Message::content).containsExactly("오늘 날씨", "맑아요.");
        assertThat(loop.ranInTransaction).isFalse();
    }

    @Test
    @DisplayName("루프가 고정 제안을 돌려주면 대화에서 승인 카드를 볼 수 있고, 승인 없이는 더 실행하지 않음")
    void showsFixedPlan() {
        fixtures.allowSite(owner.userId(), ORIGIN);
        AtomicInteger runs = new AtomicInteger();
        long taskId = create("모임 신청", input -> {
            runs.incrementAndGet();
            browser.screens.put(
                input.taskId(), TaskFixtures.form(ORIGIN + "/meetup/apply", "백엔드 모임 신청", "이름"));
            return new AskUser(PLAN);
        });

        eventually(() -> assertThat(fixtures.queued(taskId)).isZero());

        Conversation conversation = conversationService.find(owner.userId(), null, null, 30);
        assertThat(conversation.messages().getLast()).satisfies(card -> {
            assertThat(card.type()).isEqualTo(MessageType.PLAN);
            assertThat(card.payload()).containsEntry("planVersion", 1).containsEntry("target", "백엔드 모임 신청")
                .doesNotContainKey("snapshot");
        });
        assertThat(conversation.activeTasks()).singleElement().satisfies(task -> {
            assertThat(task.status()).isEqualTo(TaskStatus.AWAITING_APPROVAL);
            assertThat(task.planVersion()).isEqualTo(1);
        });
        assertThat(runs).hasValue(1);
    }

    @Test
    @DisplayName("루프의 HANDOFF와 서버가 바꾼 HANDOFF 모두 카드로 보이고, 계속을 누르면 이어서 실행")
    void continuesAfterHandoff() {
        AskCall blocked = AskCall.handoff("이름이 같은 칸이 있어요. 직접 작성해 주세요.", AskCall.HandoffReason.BLOCKED);
        for (AskCall call : List.of(blocked, PLAN)) {
            owner = fixtures.newOwner();
            fixtures.allowSite(owner.userId(), ORIGIN);
            AtomicInteger runs = new AtomicInteger();
            long taskId = create("모임 신청", input -> {
                browser.screens.put(input.taskId(), TaskFixtures.form(ORIGIN + "/meetup/apply", null, "이름"));
                return runs.incrementAndGet() == 1 ? new AskUser(call) : new Answered("이어서 끝냈어요.");
            });
            eventually(() -> assertThat(fixtures.status(taskId)).isEqualTo("AWAITING_INPUT"));

            Message card = conversationService.find(owner.userId(), null, null, 30).messages().getLast();
            assertThat(card.type()).isEqualTo(MessageType.HANDOFF);
            assertThat(card.payload()).containsEntry("reason", "BLOCKED").containsEntry("siteOrigin", ORIGIN);

            transactionTemplate.executeWithoutResult(status ->
                assertThat(taskStateService.answer(taskId, card.id())).isEqualTo(EventOutcome.ACCEPTED));

            eventually(() -> assertThat(fixtures.status(taskId)).isEqualTo("COMPLETED"));
            assertThat(runs).hasValue(2);
        }
    }

    @Test
    @DisplayName("같은 실행을 처리 중이거나 끝난 뒤에 다시 등록해도 루프는 한 번만 실행")
    void runsDuplicateEnqueueOnce() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch enqueued = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        long taskId = create("모임 신청", input -> {
            runs.incrementAndGet();
            started.countDown();
            await(enqueued);
            return new Answered("한 번만 답함");
        });
        TaskRun run = new TaskRun(taskId, 0);

        await(started);
        transactionTemplate.executeWithoutResult(status -> taskQueue.enqueue(run));
        assertThat(fixtures.queued(taskId)).isEqualTo(1);
        enqueued.countDown();
        eventually(() -> assertThat(fixtures.queued(taskId)).isZero());

        transactionTemplate.executeWithoutResult(status -> taskQueue.enqueue(run));
        eventually(() -> assertThat(fixtures.queued(taskId)).isZero());

        assertThat(runs).hasValue(1);
        assertThat(fixtures.agentMessages(taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName("이전 실행이 아직 큐에 있을 때 온 다음 사건도 유실되지 않음")
    void keepsEventDuringRun() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch resumed = new CountDownLatch(1);
        AtomicInteger runs = new AtomicInteger();
        long taskId = create("모임 신청", input -> {
            if (runs.incrementAndGet() > 1) {
                return new Answered("두 번째 실행");
            }
            firstStarted.countDown();
            await(resumed);
            return new Answered("버려질 첫 번째 결과");
        });

        await(firstStarted);
        // 첫 실행이 끝나지 않았으므로 큐에 두 실행이 함께 있음
        EventOutcome outcome = transactionTemplate.execute(status -> taskStateService.resume(taskId));
        assertThat(outcome).isEqualTo(EventOutcome.ACCEPTED);
        eventually(() -> assertThat(fixtures.status(taskId)).isEqualTo("COMPLETED"));
        resumed.countDown();
        eventually(() -> assertThat(fixtures.queued(taskId)).isZero());

        assertThat(runs).hasValue(2);
        assertThat(conversationService.find(owner.userId(), null, null, 30).messages())
            .extracting(Message::content).containsExactly("모임 신청", "두 번째 실행");
    }

    @Test
    @DisplayName("폰의 결과를 기다리는 동안 큐와 워커를 점유하지 않고, 결과가 오면 이어서 실행")
    void releasesWorkerWhileWaitingForPhone() {
        AtomicInteger runs = new AtomicInteger();
        long taskId = create("모임 신청", input ->
            runs.incrementAndGet() == 1 ? new RunOnPhone(new ReadCall(null)) : new Answered("화면을 읽었어요."));

        eventually(() -> {
            assertThat(runs).hasValue(1);
            assertThat(fixtures.queued(taskId)).isZero();
        });
        assertThat(fixtures.status(taskId)).isEqualTo("PLANNING");

        transactionTemplate.executeWithoutResult(status -> taskStateService.resume(taskId));

        eventually(() -> assertThat(fixtures.status(taskId)).isEqualTo("COMPLETED"));
        assertThat(runs).hasValue(2);
    }

    @Test
    @DisplayName("실행 중이던 워커가 죽으면 다른 워커가 이어서 끝냄")
    void recoversDeadExecution() {
        AtomicInteger runs = new AtomicInteger();
        // 죽은 워커가 가져간 상태를 커밋 전에 만들어, 이 테스트의 워커가 먼저 가져가지 못하게 함
        long taskId = transactionTemplate.execute(status -> {
            long id = create("모임 신청", input -> {
                runs.incrementAndGet();
                return new Answered("이어서 끝냈어요.");
            });
            fixtures.setStatus(id, "PLANNING");
            jdbcClient.sql("""
                UPDATE scheduled_tasks SET picked = TRUE, picked_by = 'dead-worker',
                       last_heartbeat = UTC_TIMESTAMP(6) - INTERVAL 1 HOUR
                WHERE task_name = 'agent-run' AND task_instance = ?
                """).param(new TaskRun(id, 0).jobId()).update();
            return id;
        });

        eventually(() -> assertThat(fixtures.status(taskId)).isEqualTo("COMPLETED"));
        assertThat(runs).hasValue(1);
    }

    @Test
    @DisplayName("계속 실패하면 세 번까지만 실행하고 FAILED로 끝냄")
    void givesUpAfterRetries() {
        AtomicInteger runs = new AtomicInteger();
        long taskId = create("모임 신청", input -> {
            runs.incrementAndGet();
            throw new IllegalStateException("루프 오류");
        });

        eventually(() -> assertThat(fixtures.queued(taskId)).isZero());

        assertThat(runs).hasValue(AgentRunConfig.MAX_ATTEMPTS);
        assertThat(fixtures.status(taskId)).isEqualTo("FAILED");
        assertThat(fixtures.failReason(taskId)).isEqualTo("WORKER_ERROR");
        assertThat(fixtures.agentMessages(taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName("워커의 큐 클라이언트도 트랜잭션이 취소되면 등록을 취소")
    void rollsBackEnqueueInWorker() {
        transactionTemplate.executeWithoutResult(status -> {
            taskQueue.enqueue(new TaskRun(999_999, 0));
            assertThat(fixtures.queued(999_999)).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(fixtures.queued(999_999)).isZero();
    }

    @Test
    @DisplayName("처리 중에 취소하면 큐에 남은 실행까지 버려짐")
    void cancelsRunningTask() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch canceled = new CountDownLatch(1);
        long taskId = create("모임 신청", input -> {
            started.countDown();
            await(canceled);
            return new Answered("늦은 답");
        });

        await(started);
        transactionTemplate.executeWithoutResult(
            status -> taskStateService.finish(taskId, TaskStatus.CANCELED, null, null, false));
        canceled.countDown();

        eventually(() -> assertThat(fixtures.queued(taskId)).isZero());
        assertThat(fixtures.status(taskId)).isEqualTo("CANCELED");
        assertThat(fixtures.agentMessages(taskId)).isZero();
    }

    // 워커가 바로 가져갈 수 있어, 커밋하기 전에 루프의 동작을 먼저 정함
    private long create(String request, Function<LoopInput, LoopResult> script) {
        return transactionTemplate.execute(status -> {
            long taskId = taskService.create(owner.userId(), owner.deviceId(), request).taskId();
            loop.scripts.put(taskId, script);
            return taskId;
        });
    }

    private static void eventually(ThrowingRunnable assertion) {
        Awaitility.await().atMost(Duration.ofSeconds(40)).untilAsserted(assertion);
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static class ScriptedLoop implements AgentLoop {

        final Map<Long, Function<LoopInput, LoopResult>> scripts = new ConcurrentHashMap<>();
        volatile boolean ranInTransaction;

        @Override
        public LoopResult run(LoopInput input) {
            ranInTransaction |= TransactionSynchronizationManager.isActualTransactionActive();
            return scripts.get(input.taskId()).apply(input);
        }
    }

    // 폰의 화면만 테스트가 정함. 승인과 사이트 권한은 실제 구현
    static class FixedBrowser implements ApprovalBrowser {

        final Map<Long, Screen> screens = new ConcurrentHashMap<>();

        @Override
        public Optional<Screen> findLatestScreen(long taskId, long deviceId) {
            return Optional.ofNullable(screens.get(taskId));
        }

        @Override
        public boolean mayHaveSubmitted(long taskId) {
            return false;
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
        FixedBrowser fixedBrowser() {
            return new FixedBrowser();
        }

        // A가 등록할 루프처럼 일반 Bean으로 등록해 기본 루프 대신 선택되는지도 함께 확인
        @Bean
        ScriptedLoop scriptedLoop() {
            return new ScriptedLoop();
        }

        @Bean
        @Primary
        PhoneCommandIssuer phoneCommandIssuer() {
            return (task, call) -> { };
        }
    }
}
