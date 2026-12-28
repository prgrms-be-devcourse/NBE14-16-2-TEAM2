package com.hedge.task.approval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.ResultActions;

@Import(TestPorts.class)
class RejectionApiTest extends ApprovalTestSupport {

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
    @DisplayName("거절하면 200. 제안은 취소되고 작업은 끝나며 큐에 등록하지 않음")
    void rejects() throws Exception {
        long before = version(TASK);
        jdbc.update("""
            INSERT INTO browser_commands (task_id, command_no, type, is_write, payload, status, expires_at, created_at)
            VALUES (35, 1, 'READ', FALSE, '{}', 'PENDING', NOW(6), NOW(6)), (35, 2, 'READ', FALSE, '{}', 'SENT', NOW(6), NOW(6))
            """);

        reject(DEVICE, 1, "\"  시간이 안 맞아 \"").andExpect(status().isOk())
            .andExpect(content().json("{\"taskId\":35,\"status\":\"REJECTED\"}", JsonCompareMode.STRICT));

        assertThat(planStatuses(TASK)).containsExactly("CANCELED");
        assertThat(number("""
            SELECT COUNT(*) FROM tasks WHERE status = 'REJECTED' AND version = ? AND expires_at IS NULL
              AND pending_message_id IS NULL AND fail_reason IS NULL AND NOT reconciliation_required
            """, before + 1)).isEqualTo(1);
        assertNotApproved();
        assertThat(jdbc.queryForList("SELECT status FROM browser_commands ORDER BY command_no", String.class))
            .containsExactly("CANCELED", "SENT");
        assertThat(jdbc.queryForList("SELECT content FROM task_messages WHERE role = 'USER'", String.class))
            .containsExactly("시간이 안 맞아");
    }

    @Test
    @DisplayName("이유는 없어도 되고, 그때는 대화에 남기지 않음")
    void rejectsWithoutReason() throws Exception {
        reject(DEVICE, 1, "null").andExpect(status().isOk());
        assertThat(taskStatus(TASK)).isEqualTo("REJECTED");
        assertThat(number("SELECT COUNT(*) FROM task_messages WHERE role = 'USER'")).isZero();
    }

    @Test
    @DisplayName("거절한 뒤에는 승인도 다시 거절하는 것도 409")
    void endsOnce() throws Exception {
        reject(DEVICE, 1, "null").andExpect(status().isOk());
        long version = version(TASK);
        for (ResultActions again : List.of(approve(1), reject(DEVICE, 1, "null"))) {
            again.andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVALID_STATE"))
                .andExpect(jsonPath("$.details.currentStatus").value("REJECTED"));
        }
        assertThat(version(TASK)).isEqualTo(version);
        assertNotApproved();
    }

    @Test
    @DisplayName("이미 승인한 제안은 거절할 수 없고 승인은 그대로")
    void keepsApproval() throws Exception {
        approve(1).andExpect(status().isAccepted());
        reject(DEVICE, 1, "null").andExpect(status().isConflict())
            .andExpect(jsonPath("$.details.currentStatus").value("APPROVED"));
        assertThat(planStatuses(TASK)).containsExactly("APPROVED");
        assertThat(queued()).isEqualTo(1);
    }

    @Test
    @DisplayName("본 제안이 최신이 아니면 409와 최신 버전")
    void rejectsOutdatedPlan() throws Exception {
        jdbc.update("UPDATE tasks SET status = 'PLANNING'");
        propose(TASK, PLAN);
        reject(DEVICE, 1, "null").andExpect(status().isConflict())
            .andExpect(jsonPath("$.code").value("PLAN_OUTDATED"))
            .andExpect(jsonPath("$.details.currentPlanVersion").value(2));
        assertThat(planStatuses(TASK)).containsExactly("SUPERSEDED", "PENDING");
    }

    @Test
    @DisplayName("기한이 지났거나 결과를 확인하는 중이면 거절로 끝내지 않음")
    void rejectsExpiredAndReconciling() throws Exception {
        jdbc.update("UPDATE tasks SET expires_at = NOW(6) - INTERVAL 1 MINUTE");
        reject(DEVICE, 1, "null").andExpect(status().isConflict())
            .andExpect(jsonPath("$.details.reason").value("EXPIRED"));
        jdbc.update("UPDATE tasks SET expires_at = NOW(6) + INTERVAL 1 HOUR, reconciliation_required = TRUE");
        reject(DEVICE, 1, "null").andExpect(status().isConflict())
            .andExpect(jsonPath("$.details.reason").value("RECONCILING"));
        // 아직 표시되지 않았고 명령 기록으로만 알 수 있는 경우
        jdbc.update("UPDATE tasks SET reconciliation_required = FALSE");
        browser.submitted = true;
        reject(DEVICE, 1, "null").andExpect(status().isConflict())
            .andExpect(jsonPath("$.details.reason").value("RECONCILING"));
        assertUntouched();
    }

    @Test
    @DisplayName("다른 사용자와 다른 폰은 404, 등록하지 않은 기기는 400")
    void rejectsOthers() throws Exception {
        send(2, 21, TASK, body(1, "null")).andExpect(status().isNotFound());
        reject(12, 1, "null").andExpect(status().isNotFound());
        reject(21, 1, "null").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("DEVICE_NOT_REGISTERED"));
        reject(DEVICE, 1, "\"" + "가".repeat(501) + "\"").andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.errors[0].field").value("reason"));
        assertUntouched();
    }

    @Test
    @DisplayName("정해진 폰이 없으면 거절한 폰으로 정함")
    void bindsDevice() throws Exception {
        jdbc.update("UPDATE tasks SET device_id = NULL");
        reject(12, 1, "null").andExpect(status().isOk());
        assertThat(number("SELECT device_id FROM tasks")).isEqualTo(12);
    }

    @Test
    @DisplayName("승인과 거절이 겹치면 하나만 성공하고 제안, 작업, 큐가 모두 그 결과와 같음")
    void decidesOnceConcurrently() throws Exception {
        Set<String> seen = new HashSet<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(4)) {
            for (int round = 0; round < 20; round++) {
                resetData();
                propose(TASK, PLAN);
                boolean approveFirst = round % 2 == 0; // 두 결과가 모두 나오게 함
                CyclicBarrier barrier = new CyclicBarrier(4);
                List<Future<Integer>> results = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    boolean approves = i % 2 == 0;
                    results.add(threads.submit(() -> {
                        barrier.await(10, TimeUnit.SECONDS);
                        if (approves != approveFirst) {
                            Thread.sleep(5);
                        }
                        return (approves ? approve(1) : reject(DEVICE, 1, "null")).andReturn().getResponse().getStatus();
                    }));
                }
                List<Integer> codes = new ArrayList<>();
                for (Future<Integer> result : results) {
                    codes.add(result.get(20, TimeUnit.SECONDS));
                }
                String end = taskStatus(TASK);
                seen.add(end);
                boolean approved = end.equals("APPROVED");
                assertThat(codes).containsOnlyOnce(approved ? 202 : 200).filteredOn(code -> code == 409).hasSize(3);
                assertThat(planStatuses(TASK)).containsExactly(approved ? "APPROVED" : "CANCELED");
                assertThat(queued()).isEqualTo(approved ? 1 : 0);
            }
        }
        assertThat(seen).containsExactlyInAnyOrder("APPROVED", "REJECTED");
    }

    private void assertUntouched() {
        assertThat(taskStatus(TASK)).isEqualTo("AWAITING_APPROVAL");
        assertThat(planStatuses(TASK)).containsExactly("PENDING");
        assertNotApproved();
    }

    private ResultActions reject(long deviceId, int planVersion, String reason) throws Exception {
        return send(USER, deviceId, TASK, body(planVersion, reason));
    }

    private static String body(int planVersion, String reason) {
        return "{\"decision\":\"REJECT\",\"planVersion\":%d,\"reason\":%s}".formatted(planVersion, reason);
    }
}
