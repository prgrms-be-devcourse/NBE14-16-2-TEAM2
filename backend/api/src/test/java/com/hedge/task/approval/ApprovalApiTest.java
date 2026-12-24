package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@Import(TestPorts.class)
class ApprovalApiTest extends ApprovalTestSupport {

    private static final String APPROVE = "{\"decision\":\"APPROVE\",\"planVersion\":1,\"reason\":null}";

    @Autowired
    TestPorts.FakeBrowser browser;

    @BeforeEach
    void proposePlan() {
        TestPorts.QUEUE_FAILS.set(false);
        browser.screen = form(SUBMIT);
        browser.submitted = false;
        assertThat(propose(TASK, PLAN).planVersion()).isEqualTo(1);
    }

    @Test
    @DisplayName("승인하면 202. 제안, 작업, 큐가 함께 바뀌고 응답에 내부 정보가 없음")
    void approves() throws Exception {
        long before = version(TASK);
        send(USER, DEVICE, TASK, FIXTURES.at("/approvalRequest").toString())
            .andExpect(status().isAccepted())
            .andExpect(content().json(FIXTURES.at("/approvalResponse").toString(),
                JsonCompareMode.STRICT));

        assertThat(number("SELECT COUNT(*) FROM planned_actions WHERE status = 'APPROVED' AND approved_at IS NOT NULL"))
            .isEqualTo(1);
        assertThat(number("""
            SELECT COUNT(*) FROM tasks WHERE status = 'APPROVED' AND version = ? AND pending_message_id IS NULL
              AND expires_at IS NULL AND device_id = 11
            """, before + 1)).isEqualTo(1);
        assertThat(jdbc.queryForList("SELECT task_instance FROM scheduled_tasks", String.class))
            .containsExactly(TASK + ":" + (before + 1));
    }

    @Test
    @DisplayName("본 제안이 최신이 아니면 409 PLAN_OUTDATED와 최신 버전")
    void rejectsOutdatedPlan() throws Exception {
        jdbc.update("UPDATE tasks SET status = 'PLANNING'");
        assertThat(propose(TASK, PLAN).planVersion()).isEqualTo(2);
        for (int version : List.of(1, 3)) {
            approve(version).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("PLAN_OUTDATED"))
                .andExpect(jsonPath("$.details.length()").value(1))
                .andExpect(jsonPath("$.details.currentPlanVersion").value(2));
        }
        assertNotApproved();
        assertThat(planStatuses(TASK)).containsExactly("SUPERSEDED", "PENDING");
    }

    @Test
    @DisplayName("다른 키로 다시 승인하면 409이고 상태와 큐는 한 번만 바뀜")
    void approvesOnce() throws Exception {
        approve(1).andExpect(status().isAccepted());
        long version = version(TASK);
        approve(1).andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("INVALID_STATE"))
            .andExpect(jsonPath("$.details.currentStatus").value("APPROVED"))
            .andExpect(jsonPath("$.details.reason").doesNotExist());
        assertThat(version(TASK)).isEqualTo(version);
        assertThat(queued()).isEqualTo(1);
    }

    @Test
    @DisplayName("기한이 지났거나 결과를 확인하는 중이면 이유와 함께 409")
    void rejectsExpiredAndReconciling() throws Exception {
        jdbc.update("UPDATE tasks SET expires_at = NOW(6) - INTERVAL 1 MINUTE");
        approve(1).andExpect(status().isConflict()).andExpect(jsonPath("$.details.reason").value("EXPIRED"));
        jdbc.update("UPDATE tasks SET status = 'EXPIRED', expires_at = NULL");
        approve(1).andExpect(status().isConflict()).andExpect(jsonPath("$.details.reason").value("EXPIRED"));
        jdbc.update("UPDATE tasks SET status = 'CANCELED', reconciliation_required = TRUE");
        approve(1).andExpect(status().isConflict()).andExpect(jsonPath("$.details.reason").value("RECONCILING"));
        assertNotApproved();
    }

    @Test
    @DisplayName("승인을 기다리지 않는 상태와 취소된 제안은 409")
    void rejectsWrongState() throws Exception {
        for (String status : List.of("PLANNING", "AWAITING_INPUT", "AWAITING_APP", "EXECUTING", "COMPLETED", "REJECTED",
            "CANCELED", "FAILED")) {
            jdbc.update("UPDATE tasks SET status = ?", status);
            approve(1).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details.currentStatus").value(status));
        }
        jdbc.update("UPDATE tasks SET status = 'AWAITING_APPROVAL'");
        jdbc.update("UPDATE planned_actions SET status = 'CANCELED'");
        approve(1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertNotApproved();
    }

    @Test
    @DisplayName("다른 사용자의 작업과 없는 작업은 404, 등록하지 않은 기기는 400")
    void rejectsOthers() throws Exception {
        approve(2, 21, TASK, 1).andExpect(status().isNotFound())
            .andExpect(jsonPath("$.code").value("COMMON_NOT_FOUND"))
            .andExpect(jsonPath("$.details").doesNotExist());
        approve(USER, DEVICE, 999, 1).andExpect(status().isNotFound());
        for (long device : List.of(21L, 999L)) {
            approve(USER, device, TASK, 1).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("DEVICE_NOT_REGISTERED"));
        }
        assertNotApproved();
    }

    @Test
    @DisplayName("정해진 폰은 바꾸지 않고, 아직 없으면 승인한 폰으로 정함")
    void bindsDevice() throws Exception {
        approve(USER, 12, TASK, 1).andExpect(status().isNotFound());
        assertNotApproved();
        jdbc.update("UPDATE tasks SET device_id = NULL");
        approve(USER, 12, TASK, 1).andExpect(status().isAccepted());
        assertThat(number("SELECT device_id FROM tasks")).isEqualTo(12);
    }

    @Test
    @DisplayName("제안한 뒤 사이트 허용을 해제했으면 승인할 수 없음")
    void rejectsRevokedSite() throws Exception {
        jdbc.update("UPDATE site_permissions SET status = 'REVOKED'");
        approve(1).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"));
        assertNotApproved();
    }

    @Test
    @DisplayName("사용자가 본 카드와 저장된 제안이 다르면 승인하지 않음")
    void rejectsTamperedPlan() throws Exception {
        for (String change : List.of(
            "UPDATE planned_actions SET input_values = JSON_SET(input_values, '$[0].value', '다른 사람')",
            "UPDATE planned_actions SET target_url = 'https://example.com/other'",
            "UPDATE planned_actions SET title = '다른 제안'",
            "UPDATE task_messages SET payload = JSON_REMOVE(payload, '$.snapshot')",
            "UPDATE task_messages SET payload = JSON_SET(payload, '$.snapshot.contextLabel', '다른 모임')",
            "DELETE FROM task_messages")) {
            resetData();
            propose(TASK, PLAN);
            jdbc.update(change);
            approve(1).andExpect(status().isInternalServerError());
            assertNotApproved();
        }
    }

    @Test
    @DisplayName("큐 등록에 실패하면 제안과 작업도 그대로")
    void rollsBackWithQueue() throws Exception {
        long version = version(TASK);
        TestPorts.QUEUE_FAILS.set(true);
        approve(1).andExpect(status().isInternalServerError());

        assertNotApproved();
        assertThat(taskStatus(TASK)).isEqualTo("AWAITING_APPROVAL");
        assertThat(version(TASK)).isEqualTo(version);
        TestPorts.QUEUE_FAILS.set(false);
        approve(1).andExpect(status().isAccepted());
    }

    @Test
    @DisplayName("거절은 아직 처리하지 않으며 성공으로 답하지 않음")
    void doesNotPretendToReject() throws Exception {
        send(USER, DEVICE, TASK, "{\"decision\":\"REJECT\",\"planVersion\":1,\"reason\":\"시간이 안 맞아\"}")
            .andExpect(status().isNotImplemented())
            .andExpect(jsonPath("$.code").value("REJECT_NOT_SUPPORTED"));
        assertThat(taskStatus(TASK)).isEqualTo("AWAITING_APPROVAL");
        assertNotApproved();
    }

    @Test
    @DisplayName("본문이 규격과 다르면 400. 숫자 0이나 1.5를 승인으로 바꿔 읽지 않음")
    void rejectsInvalidBody() throws Exception {
        for (String body : List.of(
            "{}", "", "[]",
            "{\"decision\":0,\"planVersion\":1}",
            "{\"decision\":\"approve\",\"planVersion\":1}",
            "{\"decision\":null,\"planVersion\":1}",
            "{\"decision\":\"APPROVE\"}",
            "{\"decision\":\"APPROVE\",\"planVersion\":null}",
            "{\"decision\":\"APPROVE\",\"planVersion\":0}",
            "{\"decision\":\"APPROVE\",\"planVersion\":-1}",
            "{\"decision\":\"APPROVE\",\"planVersion\":1.5}",
            "{\"decision\":\"APPROVE\",\"planVersion\":4294967297}",
            "{\"decision\":\"APPROVE\",\"planVersion\":true}",
            "{\"decision\":\"APPROVE\",\"planVersion\":1,\"reason\":\"%s\"}".formatted("가".repeat(501)))) {
            send(USER, DEVICE, TASK, body).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        send(USER, DEVICE, TASK, "{\"decision\":\"APPROVE\",\"planVersion\":0}")
            .andExpect(jsonPath("$.errors[0].field").value("planVersion"));
        assertNotApproved();
    }

    @Test
    @DisplayName("필수 헤더가 없거나 형식이 틀리면 400, 로그인하지 않았으면 401")
    void rejectsInvalidHeaders() throws Exception {
        String url = "/api/tasks/" + TASK + "/approval";
        for (MockHttpServletRequestBuilder request : List.of(
            post(url).header("Device-Id", DEVICE),
            post(url).header("Idempotency-Key", "key"),
            post(url).header("Device-Id", "phone").header("Idempotency-Key", "key"),
            post(url).header("Device-Id", DEVICE).header("Idempotency-Key", "a b"),
            post(url).header("Device-Id", DEVICE).header("Idempotency-Key", "k".repeat(65)))) {
            mockMvc.perform(request.contentType(MediaType.APPLICATION_JSON).content(APPROVE)
                    .with(authentication(UsernamePasswordAuthenticationToken.authenticated(USER, null, List.of()))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_INVALID_INPUT"));
        }
        mockMvc.perform(post(url).header("Device-Id", DEVICE).header("Idempotency-Key", "key")
                .contentType(MediaType.APPLICATION_JSON).content(APPROVE))
            .andExpect(status().isUnauthorized());
        assertNotApproved();
    }
}
