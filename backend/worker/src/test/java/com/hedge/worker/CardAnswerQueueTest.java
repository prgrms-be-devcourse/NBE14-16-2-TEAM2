package com.hedge.worker;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.github.kagkarlsson.scheduler.task.helper.RecurringTask;
import com.hedge.agent.tool.ActCall;
import com.hedge.agent.tool.ToolCall;
import com.hedge.task.CardAnswerService;
import com.hedge.task.Conversation.Message;
import com.hedge.task.ConversationService;
import com.hedge.task.MessageType;
import com.hedge.task.PhoneCommandIssuer;
import com.hedge.task.TaskDetail;
import com.hedge.task.TaskRef;
import com.hedge.task.TaskService;
import com.hedge.task.TaskStatus;
import com.hedge.task.queue.QueueJobs;
import com.hedge.worker.TaskFixtures.Owner;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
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
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mysql.MySQLContainer;

// 실제 db-scheduler와 실제 루프, 가짜 LLM으로 실행. 폰에 보내는 명령만 기록함
@Testcontainers
@SpringBootTest(properties = "db-scheduler.polling-interval=200ms")
class CardAnswerQueueTest {

    private static final String FORM = "https://example.com/meetup/apply";

    @Container
    @ServiceConnection
    static final MySQLContainer MYSQL = new MySQLContainer("mysql:8.4");

    @Autowired
    TaskService taskService;
    @Autowired
    CardAnswerService cardAnswerService;
    @Autowired
    ConversationService conversationService;
    @Autowired
    SchedulerClient schedulerClient;
    @Autowired
    JdbcClient jdbcClient;
    @Autowired
    RecordingIssuer issuer;

    TaskFixtures fixtures;
    Owner owner;
    long taskId;

    @BeforeEach
    void askWhere() {
        fixtures = new TaskFixtures(jdbcClient);
        owner = fixtures.newOwner();
        // 주소가 없는 요청이라 가짜 LLM이 어느 페이지인지 물어봄
        taskId = taskService.create(owner.userId(), owner.deviceId(), "모임 신청해 줘").taskId();
        eventually(() -> assertThat(detail().status()).isEqualTo(TaskStatus.AWAITING_INPUT));
    }

    @Test
    @DisplayName("워커가 저장된 답을 읽고 답에 적힌 주소를 엶")
    void opensAnsweredPage() {
        Message card = detail().messages().getLast();
        assertThat(card.type()).isEqualTo(MessageType.QUESTION);

        cardAnswerService.answer(owner.userId(), owner.deviceId(), taskId, card.id(), null, FORM + " 에서 해 줘");

        eventually(() -> assertThat(issuer.issued.get(taskId)).isEqualTo(ActCall.open(FORM)));
    }

    @Test
    @DisplayName("워커를 켜면 만료 작업이 자동으로 등록되고, 실행되면 기한이 지난 질문을 끝냄")
    void expiresBySchedule() {
        jdbcClient.sql("UPDATE tasks SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id = ?")
            .param(taskId).update();
        // 1분을 기다리지 않도록 다음 실행만 앞당김. 마침 실행 중이면 다시 시도
        eventually(() -> {
            schedulerClient.tryReschedule(QueueJobs.TASK_EXPIRY.instanceId(RecurringTask.INSTANCE), Instant.now());
            assertThat(detail().status()).isEqualTo(TaskStatus.EXPIRED);
        });
        // 끝난 뒤에도 다음 실행이 예약돼 있음
        eventually(() -> assertThat(
            schedulerClient.getScheduledExecution(QueueJobs.TASK_EXPIRY.instanceId(RecurringTask.INSTANCE)))
            .hasValueSatisfying(next -> assertThat(next.getExecutionTime()).isAfter(Instant.now().plusSeconds(30))));
    }

    private TaskDetail detail() {
        return conversationService.findTask(owner.userId(), taskId, null);
    }

    private static void eventually(ThrowingRunnable assertion) {
        Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(300))
            .untilAsserted(assertion);
    }

    static class RecordingIssuer implements PhoneCommandIssuer {

        final Map<Long, ToolCall> issued = new ConcurrentHashMap<>();

        @Override
        public void issue(TaskRef task, ToolCall call) {
            issued.put(task.taskId(), call);
        }
    }

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        RecordingIssuer recordingIssuer() {
            return new RecordingIssuer();
        }
    }
}
