package com.hedge.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.jdbc.AutodetectJdbcCustomization;
import com.hedge.agent.loop.AgentLoop;
import com.hedge.agent.loop.LoopResult;
import com.hedge.agent.loop.LoopResult.Answered;
import com.hedge.agent.loop.LoopResult.AskUser;
import com.hedge.agent.loop.LoopResult.RunOnPhone;
import com.hedge.agent.loop.LoopResult.Stopped;
import com.hedge.agent.loop.ModelCallCounter;
import com.hedge.agent.loop.ToolStep;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ReadCall;
import com.hedge.agent.tool.ToolCall;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.UserReply;
import com.hedge.task.Card;
import com.hedge.task.Conversation;
import com.hedge.task.Conversation.ActiveTask;
import com.hedge.task.Conversation.Message;
import com.hedge.task.ConversationService;
import com.hedge.task.EventOutcome;
import com.hedge.task.MessageType;
import com.hedge.task.PhoneCommandIssuer;
import com.hedge.task.TaskRef;
import com.hedge.task.TaskRunService;
import com.hedge.task.TaskService;
import com.hedge.task.TaskStateService;
import com.hedge.task.TaskStatus;
import com.hedge.task.ToolHistorySource;
import com.hedge.task.approval.ApprovalBrowser;
import com.hedge.task.approval.ApprovalBrowser.Outcome;
import com.hedge.task.approval.ApprovalService;
import com.hedge.task.queue.TaskQueue;
import com.hedge.task.queue.TaskRun;
import com.hedge.worker.TaskFixtures.Owner;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.TransactionAwareDataSourceProxy;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 큐를 돌리지 않고 진행권, 결과 반영, 외부 사건을 원하는 순서로 직접 실행
@Testcontainers
@SpringBootTest(properties = "db-scheduler.enabled=false")
class TaskRunServiceTest {

    private static final String ORIGIN = "https://example.com";
    private static final String FORM = ORIGIN + "/meetup/apply";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    TaskService taskService;

    @Autowired
    TaskRunService taskRunService;

    @Autowired
    TaskStateService taskStateService;

    @Autowired
    ApprovalService approvalService;

    @Autowired
    ConversationService conversationService;

    @Autowired
    ModelCallCounter modelCallCounter;

    @Autowired
    AgentRunner agentRunner;

    @Autowired
    TransactionTemplate transactionTemplate;

    @Autowired
    JdbcClient jdbcClient;

    @Autowired
    TestPorts ports;

    @MockitoSpyBean
    TaskQueue taskQueue;

    TaskFixtures fixtures;
    Owner owner;
    long taskId;
    TaskRun run;

    @BeforeEach
    void createTask() {
        ports.reset();
        fixtures = new TaskFixtures(jdbcClient);
        owner = fixtures.newOwner();
        TaskRef task = taskService.create(owner.userId(), owner.deviceId(), "백엔드 모임 신청해 줘");
        taskId = task.taskId();
        run = new TaskRun(taskId, task.version());
    }

    // ───── 진행권과 결과 반영 ─────

    @Test
    @DisplayName("진행권을 얻으면 PLANNING이 되고, 답을 반영하면 메시지와 함께 COMPLETED")
    void completesWithAnswer() {
        assertThat(taskRunService.start(run)).hasValueSatisfying(input -> {
            assertThat(input.request()).isEqualTo("백엔드 모임 신청해 줘");
            assertThat(input.history()).isEmpty();
        });
        assertThat(fixtures.status(taskId)).isEqualTo("PLANNING");

        assertThat(taskRunService.apply(run, new Answered("찾았어요."))).isTrue();

        assertThat(fixtures.status(taskId)).isEqualTo("COMPLETED");
        Conversation conversation = conversation();
        assertThat(conversation.messages()).extracting(Message::content)
            .containsExactly("백엔드 모임 신청해 줘", "찾았어요.");
        assertThat(conversation.activeTasks()).isEmpty();
    }

    @Test
    @DisplayName("진행권을 얻은 뒤 워커가 죽어도 같은 번호로 다시 실행해 끝냄")
    void recoversAfterCrash() {
        taskRunService.start(run);

        agentRunner.run(run);

        assertThat(fixtures.status(taskId)).isEqualTo("COMPLETED");
    }

    @Test
    @DisplayName("이미 반영한 실행이 다시 전달되면 루프를 부르지 않음")
    void skipsRedeliveredRun() {
        agentRunner.run(run);

        assertThat(taskRunService.start(run)).isEmpty();
        assertThat(fixtures.modelCalls(taskId)).isEqualTo(1);
        assertThat(fixtures.agentMessages(taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 실행이 겹쳐도 결과는 한 번만 반영")
    void appliesOnceConcurrently() throws Exception {
        taskRunService.start(run);

        List<Boolean> applied = inParallel(8, () -> taskRunService.apply(run, new Answered("찾았어요.")));

        assertThat(applied).containsOnlyOnce(true);
        assertThat(fixtures.agentMessages(taskId)).isEqualTo(1);
    }

    @ParameterizedTest
    @EnumSource(value = TaskStatus.class, names = {"CANCELED", "FAILED"})
    @DisplayName("루프가 도는 동안 작업이 끝나면 늦은 결과를 버리고 되살리지 않음")
    void discardsResultOfEndedTask(TaskStatus end) {
        taskRunService.start(run);
        assertThat(inTransaction(() -> taskStateService.finish(taskId, end, "TEST", null, false)))
            .isEqualTo(EventOutcome.ACCEPTED);

        assertThat(taskRunService.apply(run, new Answered("늦은 답"))).isFalse();
        assertThat(taskRunService.start(run)).isEmpty();
        assertThat(inTransaction(() -> taskStateService.resume(taskId))).isEqualTo(EventOutcome.ENDED);

        assertThat(fixtures.status(taskId)).isEqualTo(end.name());
        assertThat(fixtures.agentMessages(taskId)).isZero();
    }

    @Test
    @DisplayName("루프가 도는 동안 새 사건이 오면 이전 결과를 버리고 새 번호로 진행")
    void discardsStaleResult() {
        taskRunService.start(run);
        inTransaction(() -> taskStateService.resume(taskId));

        assertThat(taskRunService.apply(run, new Answered("오래된 답"))).isFalse();
        assertThat(fixtures.agentMessages(taskId)).isZero();
        assertThat(taskRunService.start(new TaskRun(taskId, run.version() + 1))).isPresent();
    }

    @Test
    @DisplayName("끝난 도구 호출은 저장한 곳과 상관없이 끝난 순서로 루프에 전달")
    void passesHistoryInOrder() {
        Instant now = Instant.now();
        ToolStep first = new ToolStep(new ReadCall(null), ToolResult.success(null));
        ToolStep second = new ToolStep(
            AskCall.question("언제로 할까요?", List.of()),
            ToolResult.success(new UserReply(UserReply.Type.ANSWERED, "1월 10일")));
        ports.history = List.of(
            new ToolHistorySource.CompletedStep(now, second),
            new ToolHistorySource.CompletedStep(now.minusSeconds(1), first));

        assertThat(taskRunService.start(run).orElseThrow().history()).containsExactly(first, second);
    }

    @Test
    @DisplayName("결과가 없는 도구 호출은 기록으로 만들 수 없음. 데이터가 없는 성공은 정상")
    void rejectsIncompleteHistory() {
        Instant now = Instant.now();
        ReadCall call = new ReadCall(null);

        assertThatIllegalArgumentException().isThrownBy(
            () -> new ToolHistorySource.CompletedStep(now, new ToolStep(call, null)));
        assertThatIllegalArgumentException().isThrownBy(
            () -> new ToolHistorySource.CompletedStep(now, new ToolStep(null, ToolResult.success(null))));
        assertThatIllegalArgumentException().isThrownBy(
            () -> new ToolHistorySource.CompletedStep(null, new ToolStep(call, ToolResult.success(null))));
        assertThat(new ToolHistorySource.CompletedStep(now, new ToolStep(call, ToolResult.success(null)))).isNotNull();
    }

    @Test
    @DisplayName("같은 실행을 여러 번 등록해도 큐에는 하나만 있음")
    void enqueuesSameRunOnce() {
        for (int i = 0; i < 3; i++) {
            transactionTemplate.executeWithoutResult(status -> taskQueue.enqueue(run));
        }

        assertThat(fixtures.queued(taskId)).isEqualTo(1);
    }

    // ───── 루프 결과별 처리 ─────

    @Test
    @DisplayName("질문은 카드로 저장하고 24시간 동안 답을 기다림. 답이 오면 새 번호로 다시 등록")
    void waitsForAnswer() {
        apply(new AskUser(AskCall.question("언제로 할까요?", List.of("1월 10일", "1월 11일"))));

        Message card = conversation().messages().getLast();
        assertThat(card.type()).isEqualTo(MessageType.QUESTION);
        assertThat(card.payload()).isEqualTo(Map.of("options", List.of(
            Map.of("id", "1", "label", "1월 10일"), Map.of("id", "2", "label", "1월 11일"))));
        ActiveTask waiting = conversation().activeTasks().getFirst();
        assertThat(waiting.status()).isEqualTo(TaskStatus.AWAITING_INPUT);
        assertThat(waiting.pendingMessageId()).isEqualTo(card.id());
        assertThat(waiting.expiresAt()).isBetween(
            Instant.now().plus(Duration.ofHours(23)), Instant.now().plus(Duration.ofHours(24)));

        // 폰의 결과나 다른 카드의 답으로는 지금 카드가 닫히지 않음
        assertThat(inTransaction(() -> taskStateService.resume(taskId))).isEqualTo(EventOutcome.NOT_ALLOWED);
        assertThat(inTransaction(() -> taskStateService.answer(taskId, card.id() - 1))).isEqualTo(EventOutcome.STALE);
        assertThat(conversation().activeTasks().getFirst()).isEqualTo(waiting);

        assertThat(inTransaction(() -> taskStateService.answer(taskId, card.id()))).isEqualTo(EventOutcome.ACCEPTED);
        assertThat(inTransaction(() -> taskStateService.answer(taskId, card.id()))).isEqualTo(EventOutcome.STALE);

        ActiveTask resumed = conversation().activeTasks().getFirst();
        assertThat(resumed.status()).isEqualTo(TaskStatus.PLANNING);
        assertThat(resumed.pendingMessageId()).isNull();
        assertThat(resumed.expiresAt()).isNull();
        assertThat(fixtures.queued(taskId)).isEqualTo(2); // 처음 요청과 답
    }

    @Test
    @DisplayName("기한이 지난 질문에는 답해도 다시 진행하지 않음")
    void rejectsExpiredAnswer() {
        apply(new AskUser(AskCall.question("언제로 할까요?", List.of())));
        jdbcClient.sql("UPDATE tasks SET expires_at = '2020-01-01' WHERE id = ?").param(taskId).update();
        long cardId = conversation().messages().getLast().id();

        assertThat(inTransaction(() -> taskStateService.answer(taskId, cardId))).isEqualTo(EventOutcome.NOT_ALLOWED);
        assertThat(inTransaction(() -> taskStateService.finish(taskId, TaskStatus.EXPIRED, null, null, false)))
            .isEqualTo(EventOutcome.ACCEPTED);
    }

    @Test
    @DisplayName("고정 제안은 확인된 사이트와 화면이 있을 때 저장되고, 카드와 activeTasks의 planVersion이 같음")
    void savesVerifiedPlan() {
        showForm("백엔드 모임 신청");

        apply(new AskUser(plan()));

        Conversation conversation = conversation();
        Message card = conversation.messages().getLast();
        assertThat(card.type()).isEqualTo(MessageType.PLAN);
        // 서버 내부의 snapshot은 없고 계약 fixture의 PLAN 항목과 순서가 같음
        assertThat(card.payload().keySet()).containsExactly(
            "planVersion", "siteOrigin", "targetUrl", "title", "fields", "reason", "target");
        assertThat(card.payload())
            .containsEntry("planVersion", 1)
            .containsEntry("target", "백엔드 모임 신청")
            .containsEntry("fields", List.of(
                Map.of("label", "이름", "value", "김민수"), Map.of("label", "참석 날짜", "value", "1월 10일")));
        assertThat(conversation.activeTasks()).singleElement().satisfies(task -> {
            assertThat(task.status()).isEqualTo(TaskStatus.AWAITING_APPROVAL);
            assertThat(task.planVersion()).isEqualTo(1);
            assertThat(task.pendingMessageId()).isNull();
            assertThat(task.expiresAt()).isNotNull();
        });
        assertThat(jdbcClient.sql("""
                SELECT COUNT(*) FROM planned_actions p JOIN task_messages m ON m.task_id = p.task_id
                WHERE p.task_id = ? AND p.status = 'PENDING' AND p.approved_at IS NULL
                  AND p.input_values = m.payload -> '$.fields'
                  AND m.payload ->> '$.snapshot.targetUrl' = ?
                """).params(taskId, FORM).query(Long.class).single()).isEqualTo(1);

        // 승인 없이 진행시킬 수 없음
        assertThat(inTransaction(() -> taskStateService.resume(taskId))).isEqualTo(EventOutcome.NOT_ALLOWED);
    }

    @Test
    @DisplayName("사이트나 제출 대상을 확인하지 못한 제안은 카드로 보여 주지 않고 실패로 끝냄")
    void rejectsUnverifiedPlan() {
        ports.screen = TaskFixtures.form(FORM, "백엔드 모임 신청", "이름", "참석 날짜");
        apply(new AskUser(plan()));
        assertThat(fixtures.failReason(taskId)).isEqualTo("SITE_NOT_ALLOWED");

        createTask();
        showForm("다른 모임");
        apply(new AskUser(plan()));

        assertThat(fixtures.status(taskId)).isEqualTo("FAILED");
        assertThat(fixtures.failReason(taskId)).isEqualTo("PLAN_MISMATCH");
        assertThat(conversation().messages()).extracting(Message::type).containsOnly(MessageType.TEXT);
        assertThat(plans()).isZero();
    }

    @Test
    @DisplayName("서버가 제출할 수 없는 화면의 제안은 저장하지 않고 HANDOFF로 바꿔 사용자를 기다림")
    void handsOffUnsubmittablePlan() {
        showForm(null);

        apply(new AskUser(plan()));

        Message card = conversation().messages().getLast();
        assertThat(card.type()).isEqualTo(MessageType.HANDOFF);
        assertThat(card.content()).isNotEqualTo(plan().content()); // 승인을 묻는 모델의 글을 그대로 쓰지 않음
        assertThat(card.payload()).isEqualTo(Map.of(
            "reason", "BLOCKED", "siteOrigin", ORIGIN,
            "options", List.of(Map.of("id", "CONTINUE", "label", "계속"))));
        assertThat(conversation().activeTasks()).singleElement().satisfies(task -> {
            assertThat(task.status()).isEqualTo(TaskStatus.AWAITING_INPUT);
            assertThat(task.pendingMessageId()).isEqualTo(card.id());
            assertThat(task.planVersion()).isNull();
        });
        assertThat(plans()).isZero();

        assertThat(inTransaction(() -> taskStateService.answer(taskId, card.id()))).isEqualTo(EventOutcome.ACCEPTED);
        assertThat(fixtures.status(taskId)).isEqualTo("PLANNING");
        assertThat(fixtures.queued(taskId)).isEqualTo(2);
    }

    @Test
    @DisplayName("반영 여부를 모르는 쓰기가 있으면 HANDOFF로 바꾸지 않고 확인이 필요한 상태로 둠")
    void doesNotHandOffUnsettledWrite() {
        showForm(null);
        ports.submitted = true;
        taskRunService.start(run);
        fixtures.setStatus(taskId, "EXECUTING");

        assertThat(taskRunService.apply(run, new AskUser(plan()))).isTrue();

        assertThat(fixtures.status(taskId)).isEqualTo("EXECUTING");
        assertThat(fixtures.reconciliationRequired(taskId)).isTrue();
        assertThat(conversation().messages()).extracting(Message::type).containsOnly(MessageType.TEXT);
    }

    @Test
    @DisplayName("루프가 도는 동안 번호가 바뀌면 늦게 온 PLAN과 HANDOFF를 저장하지 않음")
    void discardsStaleCards() {
        showForm("백엔드 모임 신청");
        taskRunService.start(run);
        inTransaction(() -> taskStateService.resume(taskId));

        assertThat(taskRunService.apply(run, new AskUser(plan()))).isFalse();
        assertThat(taskRunService.apply(
            run, new AskUser(AskCall.handoff("직접 해 주세요.", AskCall.HandoffReason.BLOCKED)))).isFalse();

        assertThat(plans()).isZero();
        assertThat(fixtures.agentMessages(taskId)).isZero();
        assertThat(fixtures.status(taskId)).isEqualTo("PLANNING");
    }

    @Test
    @DisplayName("직접 하기 카드에는 최근 화면의 사이트를 넣고, 모르면 실패로 끝냄")
    void handsOffWithKnownSite() {
        showForm(null);
        apply(new AskUser(AskCall.handoff("로그인해 주세요.", AskCall.HandoffReason.LOGIN)));

        assertThat(conversation().messages().getLast().payload())
            .containsEntry("reason", "LOGIN").containsEntry("siteOrigin", ORIGIN);
        assertThat(fixtures.status(taskId)).isEqualTo("AWAITING_INPUT");

        createTask();
        apply(new AskUser(AskCall.handoff("로그인해 주세요.", AskCall.HandoffReason.LOGIN)));
        assertThat(fixtures.failReason(taskId)).isEqualTo("SITE_UNKNOWN");
    }

    @Test
    @DisplayName("폰 명령은 기다리지 않고 저장만 하며, 저장에 실패하면 상태 변경도 취소")
    void issuesPhoneCommandAtomically() {
        ports.onIssue = task -> {
            throw new IllegalStateException("명령 저장 실패");
        };
        taskRunService.start(run);
        assertThatExceptionOfType(IllegalStateException.class)
            .isThrownBy(() -> taskRunService.apply(run, new RunOnPhone(new ReadCall(null))));
        assertThat(fixtures.version(taskId)).isEqualTo(run.version());

        ports.onIssue = task -> {
            assertThat(fixtures.version(taskId)).isEqualTo(task.version()).isEqualTo(run.version() + 1);
            return EventOutcome.ACCEPTED;
        };
        assertThat(taskRunService.apply(run, new RunOnPhone(new ReadCall(null)))).isTrue();
        assertThat(ports.issued).isEqualTo(new ReadCall(null));
        assertThat(fixtures.status(taskId)).isEqualTo("PLANNING");
        assertThat(fixtures.queued(taskId)).isEqualTo(1); // 결과가 오기 전에는 다시 등록하지 않음
        assertThat(taskRunService.start(run)).isEmpty();
    }

    @Test
    @DisplayName("폰 명령 대신 사이트 허용 카드를 같은 트랜잭션에서 띄울 수 있음")
    void asksPermissionInsteadOfCommand() {
        ports.onIssue = task ->
            taskStateService.askUser(task.taskId(), task.version(), new Card(
                MessageType.SITE_PERMISSION, "이 사이트를 열까요?",
                Map.of("siteOrigin", ORIGIN, "options", List.of(), "url", FORM)));

        apply(new RunOnPhone(new ReadCall(null)));

        assertThat(fixtures.status(taskId)).isEqualTo("AWAITING_INPUT");
        Message card = conversation().messages().getLast();
        assertThat(card.type()).isEqualTo(MessageType.SITE_PERMISSION);
        assertThat(card.payload()).containsOnlyKeys("siteOrigin", "options"); // 열려던 주소는 서버 내부용
        assertThat(inTransaction(() -> taskStateService.findPendingCard(taskId, card.id())).orElseThrow().payload())
            .containsEntry("url", FORM);
        assertThat(inTransaction(() -> taskStateService.findPendingCard(taskId, card.id() - 1))).isEmpty();
    }

    @Test
    @DisplayName("한도를 넘거나 모델이 실패하면 안내를 남기고 FAILED")
    void failsWhenStopped() {
        apply(new Stopped(Stopped.Reason.MODEL_CALL_LIMIT));

        assertThat(fixtures.status(taskId)).isEqualTo("FAILED");
        assertThat(fixtures.failReason(taskId)).isEqualTo("MODEL_CALL_LIMIT");
        assertThat(fixtures.agentMessages(taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName("모델이 완료했다고 해도 서버가 확인하지 않은 RESULT로는 COMPLETED가 되지 않음")
    void doesNotTrustReportedResult() {
        apply(new AskUser(AskCall.result("신청했어요.", "신청 완료", AskCall.Status.DONE)));

        assertThat(fixtures.status(taskId)).isEqualTo("FAILED");
        assertThat(conversation().messages()).extracting(Message::content).doesNotContain("신청했어요.");
    }

    @Test
    @DisplayName("쓰기를 실행하던 작업은 글로 답하거나 모델이 멈춰도 끝내지 않고 확인이 필요한 상태로 둠")
    void holdsUnsettledWrite() {
        for (LoopResult result : List.of(new Answered("신청했어요."), new Stopped(Stopped.Reason.MODEL_ERROR))) {
            createTask();
            ports.submitted = true;
            taskRunService.start(run);
            fixtures.setStatus(taskId, "EXECUTING");

            assertThat(taskRunService.apply(run, result)).isTrue();

            assertThat(fixtures.status(taskId)).isEqualTo("EXECUTING");
            assertThat(fixtures.reconciliationRequired(taskId)).isTrue();
            assertThat(conversation().messages()).extracting(Message::content).doesNotContain("신청했어요.");
        }
    }

    // ───── 승인한 뒤 ─────

    @Test
    @DisplayName("승인하면 워커가 승인을 다시 확인한 뒤 같은 번호로 실행을 시작하고, 기록에 승인이 있음")
    void startsApprovedPlan() {
        TaskRun approved = approvePlan();

        for (int i = 0; i < 2; i++) { // 두 번째는 시작한 뒤 워커가 죽어 다시 실행된 경우
            assertThat(taskRunService.start(approved)).hasValueSatisfying(input -> assertThat(input.history())
                .containsExactly(new ToolStep(
                    plan(), ToolResult.success(new UserReply(UserReply.Type.APPROVED, null)))));
            assertThat(fixtures.status(taskId)).isEqualTo("EXECUTING");
            assertThat(fixtures.version(taskId)).isEqualTo(approved.version());
        }
    }

    @Test
    @DisplayName("승인한 뒤 사이트 허용이나 제안이 유효하지 않게 되면 실행하지 않고 끝냄")
    void doesNotStartInvalidApproval() {
        for (String change : List.of(
            "UPDATE site_permissions SET status = 'REVOKED' WHERE user_id = (SELECT user_id FROM tasks WHERE id = ?)",
            "UPDATE planned_actions SET status = 'CANCELED' WHERE task_id = ?",
            "UPDATE planned_actions SET title = '다른 제안' WHERE task_id = ?")) {
            createTask();
            TaskRun approved = approvePlan();
            jdbcClient.sql(change).param(taskId).update();

            assertThat(taskRunService.start(approved)).isEmpty();

            assertThat(fixtures.status(taskId)).isEqualTo("FAILED");
            assertThat(fixtures.failReason(taskId)).isEqualTo("APPROVAL_NOT_VALID");
            assertThat(planStatuses()).containsExactly("CANCELED");
        }
    }

    @Test
    @DisplayName("승인받고 제출하지 않았으면 모델이 끝났다고 해도 완료가 아니라 실패로 끝내고 승인을 취소")
    void failsWhenNotSubmitted() {
        for (LoopResult result : List.of(new Answered("신청했어요."),
            new AskUser(AskCall.result("신청했어요.", "신청 완료", AskCall.Status.DONE)))) {
            createTask();
            TaskRun approved = approvePlan();
            taskRunService.start(approved);

            assertThat(taskRunService.apply(approved, result)).isTrue();

            assertThat(fixtures.status(taskId)).isEqualTo("FAILED");
            assertThat(fixtures.failReason(taskId)).isEqualTo("NOT_SUBMITTED");
            assertThat(planStatuses()).containsExactly("CANCELED");
            assertThat(conversation().messages()).extracting(Message::content).doesNotContain("신청했어요.");
        }
    }

    @Test
    @DisplayName("제출하기 전에 다시 제안하면 이전 승인을 버리고 새 승인을 기다림. 제출했을 수 있으면 다시 제안하지 못함")
    void asksAgainBeforeSubmit() {
        TaskRun approved = approvePlan();
        taskRunService.start(approved);
        assertThat(taskRunService.apply(approved, new AskUser(plan()))).isTrue();

        assertThat(fixtures.status(taskId)).isEqualTo("AWAITING_APPROVAL");
        assertThat(planStatuses()).containsExactly("SUPERSEDED", "PENDING");
        assertThat(conversation().activeTasks().getFirst().planVersion()).isEqualTo(2);

        createTask();
        approved = approvePlan();
        taskRunService.start(approved);
        ports.submitted = true;
        assertThat(taskRunService.apply(approved, new AskUser(plan()))).isTrue();
        assertThat(fixtures.status(taskId)).isEqualTo("EXECUTING");
        assertThat(fixtures.reconciliationRequired(taskId)).isTrue();
        assertThat(planStatuses()).containsExactly("APPROVED");
    }

    @Test
    @DisplayName("사이트에서 반영을 확인한 RESULT만 COMPLETED. 확인하지 못했으면 끝내지 않음")
    void completesOnlyVerifiedResult() {
        AskCall done = AskCall.result("신청했어요.", "신청 완료", AskCall.Status.DONE);
        for (Outcome outcome : List.of(Outcome.UNKNOWN, Outcome.APPLIED)) {
            createTask();
            TaskRun approved = approvePlan();
            taskRunService.start(approved);
            ports.submitted = true;
            ports.outcome = outcome;

            assertThat(taskRunService.apply(approved, new AskUser(done))).isTrue();

            boolean applied = outcome == Outcome.APPLIED;
            assertThat(fixtures.status(taskId)).isEqualTo(applied ? "COMPLETED" : "EXECUTING");
            assertThat(fixtures.reconciliationRequired(taskId)).isEqualTo(!applied);
            assertThat(planStatuses()).containsExactly(applied ? "DONE" : "APPROVED");
            assertThat(conversation().messages().getLast().type())
                .isEqualTo(applied ? MessageType.RESULT : MessageType.TEXT);
        }
        assertThat(conversation().messages().getLast().payload()).containsOnlyKeys(
            "planVersion", "siteOrigin", "targetUrl", "status", "title", "fields").containsEntry("status", "DONE");
        assertThat(jdbcClient.sql("""
                SELECT COUNT(*) FROM planned_actions
                WHERE task_id = ? AND result ->> '$.status' = 'DONE' AND executed_at IS NOT NULL
                """).param(taskId).query(Long.class).single()).isEqualTo(1);
    }

    // ───── 외부 사건 ─────

    @Test
    @DisplayName("승인을 기다리거나 승인된 작업은 공통 서비스로 진행시킬 수 없음")
    void cannotBypassApproval() {
        fixtures.setStatus(taskId, "APPROVED");
        assertThat(inTransaction(() -> taskStateService.resume(taskId))).isEqualTo(EventOutcome.NOT_ALLOWED);
        for (String status : List.of("AWAITING_APPROVAL", "AWAITING_APP")) {
            fixtures.setStatus(taskId, status);
            assertThat(inTransaction(() -> taskStateService.resume(taskId))).isEqualTo(EventOutcome.NOT_ALLOWED);
            assertThat(taskRunService.start(run)).isEmpty();
            assertThat(fixtures.status(taskId)).isEqualTo(status);
        }
    }

    @Test
    @DisplayName("같은 사건이 동시에 여러 번 와도 한 번만 등록")
    void resumesOnceConcurrently() throws Exception {
        // RECEIVED는 아직 기다리는 사건이 없음
        assertThat(inTransaction(() -> taskStateService.resume(taskId))).isEqualTo(EventOutcome.NOT_ALLOWED);

        taskRunService.start(run);
        List<EventOutcome> outcomes = inParallel(8, () -> inTransaction(() -> taskStateService.resume(taskId, run.version())));
        assertThat(outcomes).containsOnlyOnce(EventOutcome.ACCEPTED);
        assertThat(fixtures.queued(taskId)).isEqualTo(2);
    }

    @Test
    @DisplayName("호출한 쪽이 취소되면 상태 변경과 큐 등록도 함께 취소")
    void rollsBackWithCaller() {
        taskRunService.start(run);

        transactionTemplate.executeWithoutResult(status -> {
            assertThat(taskStateService.resume(taskId)).isEqualTo(EventOutcome.ACCEPTED);
            status.setRollbackOnly();
        });

        assertThat(fixtures.version(taskId)).isEqualTo(run.version());
        assertThat(fixtures.queued(taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName("폰의 결과 저장, 상태 변경, 큐 등록은 함께 커밋되고 큐 등록에 실패하면 모두 취소")
    void savesPhoneResultWithResume() {
        taskRunService.start(run);
        doThrow(new IllegalStateException("큐 등록 실패"))
            .when((TaskQueue) AopTestUtils.getUltimateTargetObject(taskQueue)).enqueue(any());
        Supplier<EventOutcome> saveResult = () -> {
            fixtures.readScreen(taskId);
            return taskStateService.resume(taskId);
        };

        assertThatExceptionOfType(IllegalStateException.class).isThrownBy(() -> inTransaction(saveResult));

        assertThat(commands()).isZero();
        assertThat(fixtures.version(taskId)).isEqualTo(run.version());
        assertThat(fixtures.queued(taskId)).isEqualTo(1);

        Mockito.reset((TaskQueue) AopTestUtils.getUltimateTargetObject(taskQueue));
        assertThat(inTransaction(saveResult)).isEqualTo(EventOutcome.ACCEPTED);

        assertThat(commands()).isEqualTo(1);
        assertThat(fixtures.version(taskId)).isEqualTo(run.version() + 1);
        assertThat(fixtures.queued(taskId)).isEqualTo(2);
    }

    @Test
    @DisplayName("없는 작업을 잠그면 예외가 아니라 빈 값")
    void locksMissingTaskAsEmpty() {
        assertThat(inTransaction(() -> taskStateService.lock(999_999L))).isEmpty();
        assertThat(inTransaction(() -> taskStateService.lock(taskId))).hasValueSatisfying(
            task -> assertThat(task.version()).isEqualTo(run.version()));
    }

    // ───── 사용자의 작업을 모두 잠그기 ─────

    @Test
    @DisplayName("끝나지 않은 작업과 반영을 확인할 작업만 ID 순서로 돌려주고, 다른 사용자의 작업은 잠그지 않음")
    void locksActiveTasksOfUser() {
        List<Long> ids = new ArrayList<>(List.of(taskId));
        for (int i = 0; i < 4; i++) {
            ids.add(taskService.create(owner.userId(), owner.deviceId(), "요청").taskId());
        }
        fixtures.setStatus(ids.get(1), "AWAITING_APPROVAL");
        inTransaction(() -> taskStateService.finish(ids.get(2), TaskStatus.CANCELED, null, null, false));
        inTransaction(() -> taskStateService.finish(ids.get(3), TaskStatus.CANCELED, null, null, true));
        inTransaction(() -> taskStateService.finish(ids.get(4), TaskStatus.FAILED, "TEST", null, true));
        Owner other = fixtures.newOwner();
        long othersTask = taskService.create(other.userId(), other.deviceId(), "요청").taskId();

        transactionTemplate.executeWithoutResult(status -> {
            assertThat(taskStateService.lockActive(owner.userId())).extracting(TaskRef::taskId)
                .containsExactly(ids.get(0), ids.get(1), ids.get(3), ids.get(4));
            assertThat(isLocked(ids.get(0))).isTrue();
            assertThat(isLocked(othersTask)).isFalse();
        });
        assertThatExceptionOfType(IllegalTransactionStateException.class)
            .isThrownBy(() -> taskStateService.lockActive(owner.userId()));
    }

    @Test
    @DisplayName("앞 번호를 기다리는 동안 뒤 번호를 먼저 잠그지 않고, 그 사이 끝난 작업은 빠짐")
    void locksInIdOrder() throws Exception {
        long later = taskService.create(owner.userId(), owner.deviceId(), "두 번째").taskId();
        // (user_id, created_at) 인덱스로 읽으면 두 번째 작업이 먼저 나오게 함
        jdbcClient.sql("UPDATE tasks SET created_at = '2020-01-01' WHERE id = ?").param(later).update();

        CompletableFuture<List<Long>> locked = transactionTemplate.execute(status -> {
            taskStateService.lock(taskId);
            CompletableFuture<List<Long>> waiting = CompletableFuture.supplyAsync(() -> inTransaction(
                () -> taskStateService.lockActive(owner.userId()).stream().map(TaskRef::taskId).toList()));
            awaitLockWait();
            assertThat(isLocked(later)).isFalse();
            taskStateService.finish(taskId, TaskStatus.CANCELED, null, null, false);
            return waiting;
        });

        assertThat(locked.get(20, TimeUnit.SECONDS)).containsExactly(later);
    }

    @Test
    @DisplayName("작업을 모두 잠근 동안에도 새 요청은 막히지 않고 저장됨")
    void createsWhileLocked() throws Exception {
        long created = transactionTemplate.execute(status -> {
            assertThat(taskStateService.lockActive(owner.userId())).hasSize(1);
            try {
                return CompletableFuture.supplyAsync(
                    () -> taskService.create(owner.userId(), owner.deviceId(), "새 요청").taskId()).get(10, TimeUnit.SECONDS);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });

        assertThat(inTransaction(() -> taskStateService.lockActive(owner.userId()))).extracting(TaskRef::taskId)
            .containsExactly(taskId, created);
    }

    @Test
    @DisplayName("모두 잠그고 끝내는 요청, 새 요청, 워커의 결과 반영이 겹쳐도 교착이 없음")
    void doesNotDeadlockWithCreateAndApply() throws Exception {
        List<TaskRun> runs = new ArrayList<>(List.of(run));
        for (int i = 0; i < 11; i++) {
            runs.add(new TaskRun(taskService.create(owner.userId(), owner.deviceId(), "요청").taskId(), 0));
        }
        runs.forEach(taskRunService::start);
        List<Callable<Object>> actions = new ArrayList<>();
        for (int i = 0; i < runs.size(); i++) {
            TaskRun each = runs.get(i);
            actions.add(() -> taskRunService.apply(each, new Answered("찾았어요.")));
            actions.add(() -> taskService.create(owner.userId(), owner.deviceId(), "새 요청"));
            if (i % 3 == 0) {
                actions.add(() -> inTransaction(() -> {
                    List<TaskRef> tasks = taskStateService.lockActive(owner.userId());
                    tasks.forEach(task -> assertThat(taskStateService.finish(
                        task.taskId(), TaskStatus.CANCELED, null, "멈췄어요.", false)).isEqualTo(EventOutcome.ACCEPTED));
                    return tasks.size();
                }));
            }
        }

        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            List<Future<Object>> futures = actions.stream().map(action -> executor.submit(() -> {
                start.await();
                return action.call();
            })).toList();
            start.countDown();
            for (Future<Object> future : futures) {
                future.get(60, TimeUnit.SECONDS); // 교착이면 예외
            }
        }
        for (TaskRun each : runs) {
            assertThat(fixtures.status(each.taskId())).isIn("COMPLETED", "CANCELED");
            assertThat(fixtures.agentMessages(each.taskId())).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("끝난 작업에 온 늦은 결과는 예외가 아니라 값으로 알려, 호출한 쪽의 저장이 유지됨")
    void keepsCallerTransactionForLateEvent() {
        inTransaction(() -> taskStateService.finish(taskId, TaskStatus.CANCELED, null, null, true));

        transactionTemplate.executeWithoutResult(status -> {
            fixtures.readScreen(taskId);
            assertThat(taskStateService.resume(taskId)).isEqualTo(EventOutcome.ENDED);
        });

        assertThat(jdbcClient.sql("SELECT COUNT(*) FROM browser_commands WHERE task_id = ?")
            .param(taskId).query(Long.class).single()).isEqualTo(1);
        // 반영 여부를 모르는 취소만 activeTasks에 남음
        assertThat(conversation().activeTasks()).singleElement().satisfies(task -> {
            assertThat(task.status()).isEqualTo(TaskStatus.CANCELED);
            assertThat(task.reconciliationRequired()).isTrue();
        });
    }

    @Test
    @DisplayName("작업을 끝내면 안내를 남기고 유효한 제안도 취소. 반영을 모르는 승인된 제안은 취소로 단정하지 않음")
    void cancelsPlanWithTask() {
        for (String[] expected : new String[][] {
            {"PENDING", "false", "CANCELED"}, {"APPROVED", "false", "CANCELED"}, {"APPROVED", "true", "APPROVED"}}) {
            createTask();
            showForm("백엔드 모임 신청");
            apply(new AskUser(plan()));
            jdbcClient.sql("UPDATE planned_actions SET status = ? WHERE task_id = ?")
                .params(expected[0], taskId).update();

            transactionTemplate.executeWithoutResult(status -> {
                taskStateService.finish(
                    taskId, TaskStatus.CANCELED, null, "사이트 허용을 해제해서 멈췄어요.", Boolean.parseBoolean(expected[1]));
                // 18번처럼 같은 트랜잭션에서 SQL로 읽어도 바뀐 상태가 보임
                assertThat(fixtures.status(taskId)).isEqualTo("CANCELED");
            });

            assertThat(jdbcClient.sql("SELECT status FROM planned_actions WHERE task_id = ?")
                .param(taskId).query(String.class).single()).isEqualTo(expected[2]);
            assertThat(conversation().messages().getLast().content()).isEqualTo("사이트 허용을 해제해서 멈췄어요.");
        }
    }

    @Test
    @DisplayName("트랜잭션 밖에서 부르거나 성공으로 끝내려 하면 거절")
    void guardsMisuse() {
        assertThatExceptionOfType(IllegalTransactionStateException.class)
            .isThrownBy(() -> taskStateService.resume(taskId));
        assertThatIllegalArgumentException().isThrownBy(
            () -> inTransaction(() -> taskStateService.finish(taskId, TaskStatus.COMPLETED, null, null, false)));
    }

    // ───── 모델 호출 횟수 ─────

    @Test
    @DisplayName("동시에 40번 불러도 20번만 허용하고, version을 바꾸지 않아 결과가 반영됨")
    void limitsModelCalls() throws Exception {
        taskRunService.start(run);

        List<Boolean> allowed = inParallel(40, () -> modelCallCounter.tryIncrease(taskId, 100));

        assertThat(allowed).filteredOn(Boolean::booleanValue).hasSize(20);
        assertThat(fixtures.modelCalls(taskId)).isEqualTo(20);
        assertThat(taskRunService.apply(run, new Answered("찾았어요."))).isTrue();
        assertThat(fixtures.modelCalls(taskId)).isEqualTo(20); // 상태를 저장하면서 되돌리지 않음
    }

    @Test
    @DisplayName("부르는 쪽의 한도가 더 작으면 그 한도를 지키고, 부른 트랜잭션이 취소돼도 횟수는 남음")
    void keepsCountAfterRollback() {
        transactionTemplate.executeWithoutResult(status -> {
            assertThat(modelCallCounter.tryIncrease(taskId, 1)).isTrue();
            status.setRollbackOnly();
        });

        assertThat(modelCallCounter.tryIncrease(taskId, 1)).isFalse();
        assertThat(fixtures.modelCalls(taskId)).isEqualTo(1);
    }

    private void apply(LoopResult result) {
        taskRunService.start(run);
        assertThat(taskRunService.apply(run, result)).isTrue();
    }

    private long plans() {
        return jdbcClient.sql("SELECT COUNT(*) FROM planned_actions WHERE task_id = ?")
            .param(taskId).query(Long.class).single();
    }

    private long commands() {
        return jdbcClient.sql("SELECT COUNT(*) FROM browser_commands WHERE task_id = ?")
            .param(taskId).query(Long.class).single();
    }

    // 다른 트랜잭션에서 바로 잠글 수 있는지 확인
    private boolean isLocked(long id) {
        return CompletableFuture.supplyAsync(() -> transactionTemplate.execute(status -> jdbcClient
            .sql("SELECT id FROM tasks WHERE id = ? FOR UPDATE SKIP LOCKED").param(id).query(Long.class).list()
            .isEmpty())).join();
    }

    // 다른 스레드가 작업 행의 잠금을 기다리기 시작할 때까지 대기. 잠금 목록은 root만 볼 수 있음
    private static void awaitLockWait() {
        JdbcClient root = JdbcClient.create(
            new DriverManagerDataSource(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword()));
        Awaitility.await().atMost(Duration.ofSeconds(10)).until(() -> root
            .sql("SELECT COUNT(*) FROM sys.innodb_lock_waits WHERE locked_table_name = 'tasks'")
            .query(Long.class).single() > 0);
    }

    private Conversation conversation() {
        return conversationService.find(owner.userId(), null, null, 30);
    }

    private <T> T inTransaction(Supplier<T> action) {
        return transactionTemplate.execute(status -> action.get());
    }

    private static <T> List<T> inParallel(int count, Callable<T> action) throws Exception {
        try (ExecutorService executor = Executors.newFixedThreadPool(8)) {
            List<Future<T>> futures = executor.invokeAll(Stream.generate(() -> action).limit(count).toList());
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        }
    }

    private static AskCall plan() {
        return AskCall.plan(
            "이렇게 신청할까요?", "백엔드 모임 신청",
            List.of(new AskCall.Field("이름", "김민수"), new AskCall.Field("참석 날짜", "1월 10일")),
            "백엔드 모임 신청", 3, "신청 마감 전");
    }

    // 허용한 사이트의 신청서를 읽은 상태. target이 null이면 제출 대상을 확인할 수 없음
    private void showForm(String target) {
        fixtures.allowSite(owner.userId(), ORIGIN);
        ports.screen = TaskFixtures.form(FORM, target, "이름", "참석 날짜");
    }

    // 제안을 승인하고 워커가 처리할 실행을 돌려줌
    private TaskRun approvePlan() {
        showForm("백엔드 모임 신청");
        apply(new AskUser(plan()));
        approvalService.approve(owner.userId(), owner.deviceId(), taskId, 1);
        return new TaskRun(taskId, fixtures.version(taskId));
    }

    private List<String> planStatuses() {
        return jdbcClient.sql("SELECT status FROM planned_actions WHERE task_id = ? ORDER BY plan_version")
            .param(taskId).query(String.class).list();
    }

    // 폰의 화면과 명령을 테스트가 정함. 승인, 사이트 권한, 큐는 실제 구현
    static class TestPorts implements ApprovalBrowser, PhoneCommandIssuer, ToolHistorySource {

        Screen screen;
        boolean submitted;
        Outcome outcome;
        List<CompletedStep> history;
        ToolCall issued;
        Function<TaskRef, EventOutcome> onIssue;

        void reset() {
            screen = null;
            submitted = false;
            outcome = Outcome.UNKNOWN;
            history = List.of();
            issued = null;
            onIssue = task -> EventOutcome.ACCEPTED;
        }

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
            return outcome;
        }

        @Override
        public void issue(TaskRef task, ToolCall call) {
            issued = call;
            assertThat(onIssue.apply(task)).isEqualTo(EventOutcome.ACCEPTED);
        }

        @Override
        public List<CompletedStep> findCompleted(long taskId) {
            return history;
        }
    }

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        TestPorts testPorts() {
            return new TestPorts();
        }

        @Bean
        AgentLoop agentLoop(ModelCallCounter modelCallCounter) {
            return new FakeAgentLoop(modelCallCounter);
        }

        // 등록만 하고 실행하지 않는 큐. api의 QueueClientConfig와 같은 설정
        @Bean
        SchedulerClient schedulerClient(DataSource dataSource) {
            DataSource transactional = new TransactionAwareDataSourceProxy(dataSource);
            return SchedulerClient.Builder.create(transactional)
                .jdbcCustomization(new AutodetectJdbcCustomization(transactional, true))
                .build();
        }
    }
}
