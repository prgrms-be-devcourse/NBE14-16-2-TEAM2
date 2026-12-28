package com.hedge.api.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.task.queue.TaskQueue;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.util.AopTestUtils;

// 카드의 답을 받는 API부터 실제 허용 저장과 거절 기록(HEDGEV2-18, 21)까지 연결해서 확인
class SitePermissionAnswerApiTest extends TaskResponseTestSupport {

    @Test
    @DisplayName("ALLOW면 카드의 사이트를 허용하고, 답과 상태와 폰과 큐가 한 번씩만 바뀜")
    void allows() throws Exception {
        long taskId = newTaskWithoutDevice();
        long cardId = ask(taskId, "SITE_PERMISSION", SITE_PERMISSION);

        answer(taskId, option(cardId, "ALLOW")).andExpect(status().isAccepted()).andExpect(content().json(
            "{\"taskId\":%d,\"status\":\"PLANNING\"}".formatted(taskId), JsonCompareMode.STRICT));

        assertThat(sites()).containsExactly("https://example.com ALLOWED");
        assertThat(commands(taskId)).isEmpty();
        assertThat(userTexts(taskId)).containsExactly("허용");
        assertAnswered(taskId);
    }

    @Test
    @DisplayName("DENY면 허용하지 않고, 열려던 주소를 보내지 않은 명령으로 기록해 루프가 알게 함")
    void denies() throws Exception {
        long taskId = newTaskWithoutDevice();
        long cardId = ask(taskId, "SITE_PERMISSION", SITE_PERMISSION);

        answer(taskId, option(cardId, "DENY")).andExpect(status().isAccepted())
            .andExpect(jsonPath("$.status").value("PLANNING"));

        assertThat(sites()).isEmpty();
        assertThat(commands(taskId)).containsExactly("OPEN FAILED SITE_NOT_ALLOWED https://example.com/secret");
        assertThat(userTexts(taskId)).containsExactly("허용 안 함");
        assertAnswered(taskId);
        mockMvc.perform(get("/api/tasks/" + taskId).with(login(userId)))
            .andExpect(content().string(Matchers.not(Matchers.containsString("secret"))));
    }

    @Test
    @DisplayName("ALLOW와 DENY가 아니거나 직접 적은 답은 400. 지난 카드, 기한이 지난 카드, 다른 폰과 사용자의 답도 허용하지 않음")
    void rejectsInvalidAnswer() throws Exception {
        long taskId = newTask("PLANNING");
        long old = ask(taskId, "SITE_PERMISSION", SITE_PERMISSION);
        long cardId = ask(taskId, "SITE_PERMISSION", SITE_PERMISSION);
        for (String body : List.of(option(cardId, "CONTINUE"), option(cardId, "allow"), text(cardId, "허용"))) {
            answer(taskId, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        answer(taskId, option(old, "ALLOW")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("QUESTION_OUTDATED"));
        answer(userId, newDevice(userId), taskId, option(cardId, "ALLOW")).andExpect(status().isNotFound());
        long stranger = newUser();
        answer(stranger, newDevice(stranger), taskId, option(cardId, "ALLOW")).andExpect(status().isNotFound());
        jdbcClient.sql("UPDATE tasks SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id = ?")
            .param(taskId).update();
        answer(taskId, option(cardId, "ALLOW")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("INVALID_STATE"))
            .andExpect(jsonPath("$.details.reason").value("EXPIRED"));

        assertThat(number("SELECT COUNT(*) FROM site_permissions WHERE user_id IN (?, ?)", userId, stranger)).isZero();
        assertUnanswered(taskId, cardId);
    }

    @Test
    @DisplayName("큐 등록이나 마지막 메시지 저장에 실패하면 허용, 거절 기록, 폰, 상태가 모두 그대로")
    void rollsBackEverything() throws Exception {
        for (String optionId : List.of("ALLOW", "DENY")) {
            long taskId = newTaskWithoutDevice();
            long cardId = ask(taskId, "SITE_PERMISSION", SITE_PERMISSION);

            doAnswer(invocation -> {
                invocation.callRealMethod();
                throw new IllegalStateException("등록 직후 실패");
            }).doCallRealMethod().when(AopTestUtils.<TaskQueue>getUltimateTargetObject(taskQueue)).enqueue(any());
            answer(taskId, option(cardId, optionId)).andExpect(status().isInternalServerError());
            assertUntouched(taskId, cardId);

            asRoot("""
                CREATE TRIGGER fail_message BEFORE INSERT ON task_messages
                FOR EACH ROW SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'fail_message'
                """);
            try {
                answer(taskId, option(cardId, optionId)).andExpect(status().isInternalServerError());
            } finally {
                asRoot("DROP TRIGGER fail_message");
            }
            assertUntouched(taskId, cardId);

            answer(taskId, option(cardId, optionId)).andExpect(status().isAccepted());
            assertAnswered(taskId);
            jdbcClient.sql("DELETE FROM site_permissions WHERE user_id = ?").param(userId).update();
        }
    }

    @Test
    @DisplayName("같은 폰에서 여러 작업에 동시에 답해도 교착 없이 모두 저장되고 사이트는 한 번만 허용됨")
    void answersWithoutDeadlock() throws Exception {
        long deadlocks = deadlocks();
        List<Callable<Integer>> answers = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            long taskId = newTask("PLANNING");
            String body = i % 2 == 0
                ? option(ask(taskId, "SITE_PERMISSION", SITE_PERMISSION), "ALLOW") : option(ask(taskId, "HANDOFF", HANDOFF), "CONTINUE");
            answers.add(() -> answer(taskId, body).andReturn().getResponse().getStatus());
        }
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            for (Future<Integer> result : threads.invokeAll(answers)) {
                assertThat(result.get()).isEqualTo(202);
            }
        }
        assertThat(sites()).containsExactly("https://example.com ALLOWED");
        assertThat(deadlocks()).isEqualTo(deadlocks);
    }

    private long newTaskWithoutDevice() {
        long taskId = newTask("PLANNING");
        jdbcClient.sql("UPDATE tasks SET device_id = NULL WHERE id = ?").param(taskId).update();
        return taskId;
    }

    private void assertAnswered(long taskId) {
        assertThat(number("""
            SELECT COUNT(*) FROM tasks WHERE id = ? AND status = 'PLANNING' AND version = 1 AND device_id = ?
              AND pending_message_id IS NULL AND expires_at IS NULL
            """, taskId, deviceId)).isEqualTo(1);
        assertThat(queued(taskId)).isEqualTo(1);
    }

    private void assertUnanswered(long taskId, long cardId) {
        assertThat(number("""
            SELECT COUNT(*) FROM tasks WHERE id = ? AND status = 'AWAITING_INPUT' AND version = 0
              AND pending_message_id = ?
            """, taskId, cardId)).isEqualTo(1);
        assertThat(commands(taskId)).isEmpty();
        assertThat(userTexts(taskId)).isEmpty();
        assertThat(queued(taskId)).isZero();
    }

    private void assertUntouched(long taskId, long cardId) {
        assertUnanswered(taskId, cardId);
        assertThat(number("SELECT COUNT(*) FROM tasks WHERE id = ? AND device_id IS NULL", taskId)).isEqualTo(1);
        assertThat(sites()).isEmpty();
    }

    private List<String> sites() {
        return jdbcClient.sql("SELECT CONCAT(site_origin, ' ', status) FROM site_permissions WHERE user_id = ?")
            .param(userId).query(String.class).list();
    }

    private List<String> commands(long taskId) {
        return jdbcClient.sql("""
            SELECT CONCAT_WS(' ', type, status, error_code, payload ->> '$.url') FROM browser_commands
            WHERE task_id = ? ORDER BY command_no
            """).param(taskId).query(String.class).list();
    }
}
