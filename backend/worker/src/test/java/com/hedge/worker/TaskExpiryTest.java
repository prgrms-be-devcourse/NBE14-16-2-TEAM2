package com.hedge.worker;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.hedge.common.error.BusinessException;
import com.hedge.task.TaskDetail;
import com.hedge.task.TaskExpiryService;
import com.hedge.task.TaskStatus;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class TaskExpiryTest extends WaitingTaskTestSupport {

    @Autowired
    TaskExpiryService expiryService;

    @Autowired
    TaskExpirer expirer;

    @Test
    @DisplayName("24시간이 되기 직전에는 그대로 두고, 정확히 24시간부터 끝냄")
    void expiresAtExactBoundary() {
        for (var call : List.of(QUESTION, PLAN)) {
            newTask();
            ask(call);
            Instant expiresAt = detail().expiresAt();
            assertThat(expiresAt).isBetween(
                Instant.now().plus(Duration.ofHours(24)).minusSeconds(60), Instant.now().plus(Duration.ofHours(24)));

            Instant before = expiresAt.minus(1, ChronoUnit.MICROS);
            assertThat(expiryService.findDue(before)).doesNotContain(taskId);
            assertThat(expiryService.expire(taskId, before)).isFalse();
            assertThat(detail().status().isTerminal()).isFalse();

            assertThat(expiryService.findDue(expiresAt)).contains(taskId);
            assertThat(expiryService.expire(taskId, expiresAt)).isTrue();
            assertThat(detail().status()).isEqualTo(TaskStatus.EXPIRED);
        }
    }

    @Test
    @DisplayName("질문이 만료되면 안내를 남기고 끝나며, 다시 실행하거나 답할 수 없음")
    void expiresQuestion() {
        long cardId = ask(QUESTION);
        long version = fixtures.version(taskId);
        int queued = fixtures.queued(taskId);

        expirer.run(later());

        TaskDetail expired = detail();
        assertThat(expired.status()).isEqualTo(TaskStatus.EXPIRED);
        assertThat(expired.pendingMessageId()).isNull();
        assertThat(expired.expiresAt()).isNull();
        assertThat(expired.reconciliationRequired()).isFalse();
        assertThat(expired.messages().getLast().content()).contains("24시간").doesNotContain("반영");
        assertThat(fixtures.version(taskId)).isEqualTo(version + 1);
        assertThat(fixtures.queued(taskId)).isEqualTo(queued);

        expirer.run(later()); // 다시 실행해도 한 번만
        assertThat(detail()).isEqualTo(expired);
        assertInvalidState(() -> answer(cardId, "1", null));
    }

    @Test
    @DisplayName("제안이 만료되면 제안과 보내지 않은 명령을 취소하고, 승인도 거절도 할 수 없음")
    void expiresPlan() {
        ask(PLAN);
        newCommand(1, "PENDING");

        expirer.run(later());

        assertThat(detail().status()).isEqualTo(TaskStatus.EXPIRED);
        assertThat(detail().planVersion()).isNull();
        assertThat(planStatuses()).containsExactly("CANCELED");
        assertThat(commandStatuses()).containsExactly("CANCELED");
        assertInvalidState(() -> approvalService.approve(owner.userId(), owner.deviceId(), taskId, 1));
        assertInvalidState(() -> approvalService.reject(owner.userId(), owner.deviceId(), taskId, 1, null));
    }

    @Test
    @DisplayName("이미 보낸 쓰기의 반영 여부를 모르면 취소로 단정하지 않고, 확인이 필요하다고 남김")
    void keepsUnknownOutcome() {
        for (boolean marked : List.of(true, false)) { // 이미 표시된 작업과 명령 기록으로만 알 수 있는 작업
            newTask();
            browser.submitted = false;
            ask(PLAN);
            approve();
            ask(QUESTION);
            newCommand(1, "SENT");
            newCommand(2, "PENDING");
            browser.submitted = !marked;
            jdbcClient.sql("UPDATE tasks SET reconciliation_required = ? WHERE id = ?").params(marked, taskId).update();

            expirer.run(later());

            assertThat(detail().status()).isEqualTo(TaskStatus.EXPIRED);
            assertThat(detail().reconciliationRequired()).isTrue();
            assertThat(detail().messages().getLast().content()).contains("반영됐는지 확인하지 못했어요");
            assertThat(planStatuses()).containsExactly("APPROVED");
            assertThat(commandStatuses()).containsExactly("SENT", "CANCELED");
        }
    }

    @Test
    @DisplayName("앱을 기다리거나 진행 중이거나 끝난 작업은 기한이 남아 있어도 건드리지 않음")
    void ignoresOtherStates() {
        ask(QUESTION);
        for (TaskStatus status : TaskStatus.values()) {
            if (status == TaskStatus.AWAITING_INPUT || status == TaskStatus.AWAITING_APPROVAL) {
                continue;
            }
            fixtures.setStatus(taskId, status.name());
            assertThat(expiryService.findDue(later())).doesNotContain(taskId);
            assertThat(expiryService.expire(taskId, later())).isFalse();
            assertThat(detail().status()).isEqualTo(status);
        }
    }

    // 답은 지금 시각으로, 만료는 기한이 지난 시각으로 판단하게 해 둘 다 가능한 순간을 만듦
    @Test
    @DisplayName("만료와 답이 겹치면 하나만 반영됨")
    void racesWithAnswer() throws Exception {
        Set<TaskStatus> seen = new HashSet<>();
        for (int round = 0; round < 20; round++) {
            newTask();
            long cardId = ask(QUESTION);
            boolean answered = race(round, () -> answer(cardId, "1", null));

            seen.add(detail().status());
            assertThat(detail().status()).isEqualTo(answered ? TaskStatus.PLANNING : TaskStatus.EXPIRED);
            assertThat(fixtures.queued(taskId)).isEqualTo(answered ? 2 : 1); // 처음 요청과 답
            assertThat(detail().messages().getLast().content()).satisfies(last ->
                assertThat(last.equals("1월 10일")).isEqualTo(answered));
        }
        assertThat(seen).containsExactlyInAnyOrder(TaskStatus.PLANNING, TaskStatus.EXPIRED);
    }

    @Test
    @DisplayName("만료와 승인이 겹치면 하나만 반영되고, 만료된 작업에 승인이 남지 않음")
    void racesWithApproval() throws Exception {
        Set<TaskStatus> seen = new HashSet<>();
        for (int round = 0; round < 20; round++) {
            newTask();
            ask(PLAN);
            boolean approved = race(round, () -> approvalService.approve(owner.userId(), owner.deviceId(), taskId, 1));

            seen.add(detail().status());
            assertThat(detail().status()).isEqualTo(approved ? TaskStatus.APPROVED : TaskStatus.EXPIRED);
            assertThat(planStatuses()).containsExactly(approved ? "APPROVED" : "CANCELED");
            assertThat(fixtures.queued(taskId)).isEqualTo(approved ? 2 : 1);
        }
        assertThat(seen).containsExactlyInAnyOrder(TaskStatus.APPROVED, TaskStatus.EXPIRED);
    }

    // 워커가 여러 개이거나 스케줄러가 도는 동안 직접 실행한 경우. 모두 같은 목록을 읽은 뒤 끝내려고 함
    @Test
    @DisplayName("만료 실행이 겹쳐도 한 번만 끝내고 안내도 하나만 남김")
    void expiresOnceWhenRunsOverlap() throws Exception {
        int runs = 4;
        for (int round = 0; round < 10; round++) {
            newTask();
            ask(round % 2 == 0 ? QUESTION : PLAN);
            long version = fixtures.version(taskId);
            int messages = detail().messages().size();
            Instant now = later();
            CyclicBarrier barrier = new CyclicBarrier(runs);
            List<Future<Boolean>> results;
            try (ExecutorService threads = Executors.newFixedThreadPool(runs)) {
                results = IntStream.range(0, runs).mapToObj(i -> threads.submit(() -> {
                    assertThat(expiryService.findDue(now)).contains(taskId);
                    barrier.await(10, TimeUnit.SECONDS);
                    return expiryService.expire(taskId, now);
                })).toList();
            }

            int expired = 0;
            for (Future<Boolean> result : results) {
                expired += result.get() ? 1 : 0; // 하나라도 예외면 실패
            }
            assertThat(expired).isEqualTo(1);
            assertThat(detail().status()).isEqualTo(TaskStatus.EXPIRED);
            assertThat(fixtures.version(taskId)).isEqualTo(version + 1);
            assertThat(detail().messages()).hasSize(messages + 1);
        }
    }

    @Test
    @DisplayName("작업 하나를 끝내지 못해도 나머지는 끝냄")
    void continuesAfterFailure() {
        TaskExpiryService service = mock(TaskExpiryService.class);
        when(service.findDue(any())).thenReturn(List.of(1L, 2L, 3L));
        doThrow(new IllegalStateException("잠금 실패")).when(service).expire(2L, Instant.EPOCH);

        new TaskExpirer(service).run(Instant.EPOCH);

        verify(service).expire(1L, Instant.EPOCH);
        verify(service).expire(3L, Instant.EPOCH);
    }

    // 사용자의 결정이 반영됐으면 true. 만료의 결과는 항상 그 반대여야 함
    private boolean race(int round, Runnable decision) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(2);
        Callable<Boolean> decide = () -> {
            barrier.await(10, TimeUnit.SECONDS);
            Thread.sleep(round % 2 == 0 ? 0 : 5); // 두 결과가 모두 나오게 함
            try {
                decision.run();
                return true;
            } catch (BusinessException e) {
                assertThat(e.getErrorCode().getCode()).isEqualTo("INVALID_STATE");
                assertThat(e.getDetails()).isEqualTo(Map.of("currentStatus", currentStatus(e), "reason", "EXPIRED"));
                return false;
            }
        };
        Callable<Boolean> expire = () -> {
            barrier.await(10, TimeUnit.SECONDS);
            Thread.sleep(round % 2 == 0 ? 5 : 0);
            return expiryService.expire(taskId, later());
        };
        try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
            Future<Boolean> decided = threads.submit(decide);
            Future<Boolean> expired = threads.submit(expire);
            assertThat(expired.get(20, TimeUnit.SECONDS)).isEqualTo(!decided.get(20, TimeUnit.SECONDS));
            return decided.get();
        }
    }

    private static Object currentStatus(BusinessException e) {
        assertThat(e.getDetails().get("currentStatus")).hasToString("EXPIRED");
        return e.getDetails().get("currentStatus");
    }

    private static void assertInvalidState(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class, e -> {
            assertThat(e.getErrorCode().getCode()).isEqualTo("INVALID_STATE");
            assertThat(e.getDetails()).containsEntry("reason", "EXPIRED");
        });
    }

    private static Instant later() {
        return Instant.now().plus(Duration.ofHours(25));
    }

    private void newCommand(int commandNo, String status) {
        jdbcClient.sql("""
            INSERT INTO browser_commands (task_id, command_no, type, is_write, payload, status, expires_at, created_at)
            VALUES (?, ?, 'READ', FALSE, '{}', ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(taskId, commandNo, status).update();
    }

    private List<String> commandStatuses() {
        return jdbcClient.sql("SELECT status FROM browser_commands WHERE task_id = ? ORDER BY command_no")
            .param(taskId).query(String.class).list();
    }
}
