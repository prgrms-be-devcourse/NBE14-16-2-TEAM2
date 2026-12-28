package com.hedge.api.task;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Arrays;
import java.util.List;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

class TaskDetailApiTest extends TaskResponseTestSupport {

    private static final String PLAN = """
        {"planVersion": 2, "siteOrigin": "https://example.com", "targetUrl": "https://example.com/meetup/apply",
         "title": "백엔드 모임 신청", "fields": [{"label": "이름", "value": "김민수"}], "reason": null,
         "target": "백엔드 모임 신청", "snapshot": {"actionUrl": "https://example.com/secret"}}
        """;

    @Test
    @DisplayName("명세와 같은 모양. 유효한 제안의 버전을 넣고 서버 내부 정보는 뺌")
    void matchesSpecification() throws Exception {
        long taskId = newTask("AWAITING_APPROVAL");
        jdbcClient.sql("UPDATE tasks SET expires_at = '2027-01-06 00:00:05.9' WHERE id = ?").param(taskId).update();
        newPlan(taskId, 1, "SUPERSEDED");
        newPlan(taskId, 2, "PENDING");
        long messageId = newMessage(taskId, "PLAN", "이 내용으로 신청할까요?", PLAN);

        find(taskId, "").andExpect(status().isOk()).andExpect(content().json("""
            {
              "taskId": %d, "status": "AWAITING_APPROVAL", "source": "USER", "planVersion": 2, "pendingMessageId": null,
              "expiresAt": "2027-01-06T09:00:05+09:00", "reconciliationRequired": false, "failReason": null,
              "messages": [{
                "id": %d, "role": "AGENT", "type": "PLAN", "content": "이 내용으로 신청할까요?",
                "payload": {
                  "planVersion": 2, "siteOrigin": "https://example.com",
                  "targetUrl": "https://example.com/meetup/apply", "title": "백엔드 모임 신청",
                  "fields": [{"label": "이름", "value": "김민수"}], "reason": null, "target": "백엔드 모임 신청"
                },
                "createdAt": "2027-01-05T09:00:00+09:00"
              }]
            }
            """.formatted(taskId, messageId), JsonCompareMode.STRICT));
    }

    @Test
    @DisplayName("after보다 새로운 이 작업의 메시지만 오래된 순서로. 생략하면 전체")
    void filtersMessages() throws Exception {
        long taskId = newTask("PLANNING");
        long first = newMessage(taskId, "TEXT", "하나", null);
        newMessage(newTask("PLANNING"), "TEXT", "다른 작업", null);
        long second = newMessage(taskId, "TEXT", "둘", null);
        long third = newMessage(taskId, "TEXT", "셋", null);

        expectIds(taskId, "", first, second, third);
        expectIds(taskId, "?after=" + first, second, third);
        expectIds(taskId, "?after=" + third);
        find(taskId, "?after=first").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
    }

    @Test
    @DisplayName("답을 기다리는 카드와 확인 중인 끝난 작업의 상태가 보이고, 카드의 내부 주소와 답의 연결 정보는 없음")
    void showsState() throws Exception {
        long waiting = newTask("PLANNING");
        long handoff = ask(waiting, "HANDOFF", HANDOFF);
        answer(waiting, option(handoff, "CONTINUE")).andExpect(status().isAccepted());
        long cardId = ask(waiting, "SITE_PERMISSION", SITE_PERMISSION);
        find(waiting, "").andExpect(jsonPath("$.pendingMessageId").value(cardId))
            .andExpect(jsonPath("$.messages[1].role").value("USER"))
            .andExpect(jsonPath("$.messages[1].payload").isEmpty())
            .andExpect(jsonPath("$.messages[2].payload.options.length()").value(2))
            .andExpect(content().string(Matchers.not(Matchers.containsString("secret"))))
            .andExpect(content().string(Matchers.not(Matchers.containsString("reply"))));

        long ended = newTask("FAILED");
        jdbcClient.sql("UPDATE tasks SET fail_reason = 'MODEL_ERROR', reconciliation_required = TRUE WHERE id = ?")
            .param(ended).update();
        find(ended, "").andExpect(jsonPath("$.failReason").value("MODEL_ERROR"))
            .andExpect(jsonPath("$.reconciliationRequired").value(true))
            .andExpect(jsonPath("$.planVersion").isEmpty())
            .andExpect(jsonPath("$.messages").isEmpty());
    }

    @Test
    @DisplayName("없는 작업과 다른 사용자의 작업은 똑같이 404, 로그인하지 않았으면 401")
    void hidesOthers() throws Exception {
        long taskId = newTask("PLANNING");
        userId = newUser();
        for (long id : new long[] {taskId, 999_999}) {
            find(id, "").andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"));
        }
        mockMvc.perform(get("/api/tasks/" + taskId)).andExpect(status().isUnauthorized());
    }

    private ResultActions find(long taskId, String query) throws Exception {
        return mockMvc.perform(get("/api/tasks/" + taskId + query).with(login(userId)));
    }

    private void expectIds(long taskId, String query, long... ids) throws Exception {
        Integer[] expected = Arrays.stream(ids).mapToObj(id -> (int) id).toArray(Integer[]::new);
        find(taskId, query).andExpect(status().isOk())
            .andExpect(jsonPath("$.messages[*].id").value(Matchers.equalTo(List.of(expected))));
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
