package com.hedge.api.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.hedge.task.queue.TaskQueue;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.util.AopTestUtils;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

class CardAnswerApiTest extends TaskResponseTestSupport {

    @Test
    @DisplayName("선택지를 고르면 202. 카드의 글이 대화에 남고 상태, 번호, 큐가 함께 바뀜")
    void answersWithOption() throws Exception {
        long taskId = newTask("PLANNING");
        long cardId = ask(taskId, "QUESTION", QUESTION);

        answer(taskId, option(cardId, "2")).andExpect(status().isAccepted())
            .andExpect(content().json(
                "{\"taskId\":%d,\"status\":\"PLANNING\"}".formatted(taskId), JsonCompareMode.STRICT));

        assertThat(number("""
            SELECT COUNT(*) FROM tasks WHERE id = ? AND status = 'PLANNING' AND version = 1
              AND pending_message_id IS NULL AND expires_at IS NULL
            """, taskId)).isEqualTo(1);
        assertThat(number("""
            SELECT COUNT(*) FROM task_messages WHERE task_id = ? AND role = 'USER' AND type = 'TEXT'
              AND content = '1월 11일' AND payload -> '$.reply.messageId' = ? AND payload ->> '$.reply.optionId' = '2'
            """, taskId, cardId)).isEqualTo(1);
        assertThat(number("SELECT COUNT(*) FROM scheduled_tasks WHERE task_instance = ?", taskId + ":1")).isEqualTo(1);
        // 연결 정보는 서버 내부용
        mockMvc.perform(get("/api/messages").with(login(userId)))
            .andExpect(jsonPath("$.messages[1].content").value("1월 11일"))
            .andExpect(jsonPath("$.messages[1].payload").isEmpty())
            .andExpect(content().string(Matchers.not(Matchers.containsString("reply"))));
    }

    @Test
    @DisplayName("질문에는 선택지가 있어도 직접 적을 수 있고, 앞뒤 공백을 뺀 1~1000자만 받음")
    void answersWithText() throws Exception {
        long taskId = newTask("PLANNING");
        long cardId = ask(taskId, "QUESTION", QUESTION);
        for (String text : List.of("", "  ", "가".repeat(1001))) {
            answer(taskId, text(cardId, text)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[0].field").value("text"));
        }
        answer(taskId, text(cardId, " 토요일로 바꿔 줘 ")).andExpect(status().isAccepted());
        assertThat(userTexts(taskId)).containsExactly("토요일로 바꿔 줘");
    }

    @Test
    @DisplayName("직접 하기 카드는 CONTINUE만 받음")
    void continuesHandoff() throws Exception {
        long taskId = newTask("PLANNING");
        long cardId = ask(taskId, "HANDOFF", HANDOFF);
        for (String body : List.of(option(cardId, "ALLOW"), text(cardId, "계속"))) {
            expectInvalid(taskId, body);
        }
        answer(taskId, option(cardId, "CONTINUE")).andExpect(status().isAccepted());
        assertThat(userTexts(taskId)).containsExactly("계속");
        assertThat(queued(taskId)).isEqualTo(1);
    }

    @Test
    @DisplayName("답이 없거나 둘 다 있거나 카드에 없는 선택지거나 번호가 정수가 아니면 400")
    void rejectsInvalidBody() throws Exception {
        long taskId = newTask("PLANNING");
        long cardId = ask(taskId, "QUESTION", QUESTION);
        for (String body : List.of(
            "", "[]", "{}", "{\"messageId\":%d}".formatted(cardId),
            "{\"messageId\":%d,\"optionId\":\"1\",\"text\":\"답\"}".formatted(cardId),
            "{\"messageId\":%d.5,\"optionId\":\"1\"}".formatted(cardId),
            "{\"messageId\":null,\"optionId\":\"1\"}", "{\"messageId\":0,\"optionId\":\"1\"}",
            "{\"messageId\":99999999999999999999,\"optionId\":\"1\"}",
            option(cardId, "3"), option(cardId, "CONTINUE"), option(cardId, ""))) {
            expectInvalid(taskId, body);
        }
        long open = newTask("PLANNING");
        expectInvalid(open, option(ask(open, "QUESTION", "{\"options\": []}"), "1"));
    }

    @Test
    @DisplayName("기다리는 카드가 아니면 QUESTION_OUTDATED. 지난 카드, 다른 작업의 카드, 없는 카드")
    void rejectsOutdatedCard() throws Exception {
        long other = newTask("PLANNING");
        long othersCard = ask(other, "QUESTION", QUESTION);
        long taskId = newTask("PLANNING");
        long old = ask(taskId, "QUESTION", QUESTION);
        answer(taskId, option(old, "1")).andExpect(status().isAccepted());
        ask(taskId, "QUESTION", QUESTION); // 글과 선택지가 똑같은 새 질문

        for (long card : List.of(old, othersCard, 999_999L)) {
            answer(taskId, option(card, "1")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("QUESTION_OUTDATED"));
        }
        assertThat(taskStatus(taskId)).isEqualTo("AWAITING_INPUT");
        assertThat(taskStatus(other)).isEqualTo("AWAITING_INPUT");
        assertThat(userTexts(taskId)).containsExactly("1월 10일");
    }

    @Test
    @DisplayName("답을 기다리는 상태가 아니거나 24시간이 지났으면 INVALID_STATE")
    void rejectsWrongState() throws Exception {
        long taskId = newTask("PLANNING");
        long cardId = ask(taskId, "QUESTION", QUESTION);
        jdbcClient.sql("UPDATE tasks SET expires_at = UTC_TIMESTAMP(6) - INTERVAL 1 SECOND WHERE id = ?")
            .param(taskId).update();
        answer(taskId, option(cardId, "1")).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("INVALID_STATE"))
            .andExpect(jsonPath("$.details.reason").value("EXPIRED"));

        for (String status : List.of("PLANNING", "AWAITING_APPROVAL", "EXECUTING", "COMPLETED", "CANCELED", "EXPIRED")) {
            jdbcClient.sql("UPDATE tasks SET status = ? WHERE id = ?").params(status, taskId).update();
            answer(taskId, option(cardId, "1")).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details.currentStatus").value(status));
        }
        assertThat(queued(taskId)).isZero();
        assertThat(userTexts(taskId)).isEmpty();
    }

    @Test
    @DisplayName("없는 작업, 다른 사용자의 작업, 다른 폰에 정해진 작업은 404. 등록하지 않은 기기는 400")
    void rejectsOthers() throws Exception {
        long taskId = newTask("PLANNING");
        String body = option(ask(taskId, "QUESTION", QUESTION), "1");
        long stranger = newUser();
        long strangersDevice = newDevice(stranger);

        answer(stranger, strangersDevice, taskId, body).andExpect(status().isNotFound());
        answer(999_999, body).andExpect(status().isNotFound());
        answer(userId, newDevice(userId), taskId, body).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"));
        answer(userId, strangersDevice, taskId, body).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("DEVICE_NOT_REGISTERED"));
        assertThat(taskStatus(taskId)).isEqualTo("AWAITING_INPUT");
    }

    @Test
    @DisplayName("필수 헤더가 없거나 형식이 틀리면 400, 로그인하지 않았으면 401")
    void rejectsInvalidHeaders() throws Exception {
        long taskId = newTask("PLANNING");
        String body = option(ask(taskId, "QUESTION", QUESTION), "1");
        String url = "/api/tasks/" + taskId + "/messages";
        for (MockHttpServletRequestBuilder request : List.of(
            post(url).header("Device-Id", deviceId), post(url).header("Idempotency-Key", "key"),
            post(url).header("Device-Id", deviceId).header("Idempotency-Key", "a b"))) {
            mockMvc.perform(request.with(login(userId)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        mockMvc.perform(post(url)).andExpect(status().isUnauthorized());
        assertThat(taskStatus(taskId)).isEqualTo("AWAITING_INPUT");
    }

    @Test
    @DisplayName("정해진 폰이 없으면 답한 폰으로 정하고, 큐 등록에 실패하면 폰, 답, 상태가 모두 그대로")
    void rollsBackWithQueue() throws Exception {
        long taskId = newTask("PLANNING");
        long cardId = ask(taskId, "QUESTION", QUESTION);
        jdbcClient.sql("UPDATE tasks SET device_id = NULL WHERE id = ?").param(taskId).update();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new IllegalStateException("등록 직후 실패");
        }).doCallRealMethod().when(AopTestUtils.<TaskQueue>getUltimateTargetObject(taskQueue)).enqueue(any());

        answer(taskId, option(cardId, "1")).andExpect(status().isInternalServerError());
        assertThat(number("""
            SELECT COUNT(*) FROM tasks WHERE id = ? AND status = 'AWAITING_INPUT' AND version = 0 AND device_id IS NULL
              AND pending_message_id = ? AND expires_at IS NOT NULL
            """, taskId, cardId)).isEqualTo(1);
        assertThat(userTexts(taskId)).isEmpty();
        assertThat(queued(taskId)).isZero();

        answer(taskId, option(cardId, "1")).andExpect(status().isAccepted());
        assertThat(number("SELECT device_id FROM tasks WHERE id = ?", taskId)).isEqualTo(deviceId);
    }

    @Test
    @DisplayName("같은 카드에 동시에 여러 번 답해도 하나만 저장됨")
    void answersOnceConcurrently() throws Exception {
        long taskId = newTask("PLANNING");
        long cardId = ask(taskId, "QUESTION", QUESTION);
        Callable<Integer> answer = () -> answer(taskId, option(cardId, "1")).andReturn().getResponse().getStatus();
        List<Integer> codes = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(6)) {
            for (Future<Integer> result : threads.invokeAll(Collections.nCopies(6, answer))) {
                codes.add(result.get());
            }
        }
        assertThat(codes).containsOnlyOnce(202).filteredOn(code -> code == 409).hasSize(5);
        assertThat(userTexts(taskId)).hasSize(1);
        assertThat(queued(taskId)).isEqualTo(1);
    }

    private void expectInvalid(long taskId, String body) throws Exception {
        answer(taskId, body).andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        assertThat(taskStatus(taskId)).isEqualTo("AWAITING_INPUT");
        assertThat(userTexts(taskId)).isEmpty();
    }
}
