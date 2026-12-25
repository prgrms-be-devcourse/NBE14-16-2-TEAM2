package com.hedge.browser.command;

import java.util.Optional;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

// 다른 티켓이 소유한 테이블에서 전달 판단에 필요한 값만 읽음. 상태는 바꾸지 않음
@Component
@RequiredArgsConstructor
class TaskRows {

    private static final Set<String> RUNNING = Set.of("PLANNING", "APPROVED", "EXECUTING");
    private static final Set<String> TERMINAL = Set.of("COMPLETED", "REJECTED", "CANCELED", "EXPIRED", "FAILED");

    private final JdbcClient jdbcClient;

    record TaskRow(long id, long userId, Long deviceId, String status, boolean reconciliationRequired) {

        // 취소된 작업은 반영 여부를 확인할 때만 명령을 받음
        boolean acceptsCommands() {
            return RUNNING.contains(status) || (status.equals("CANCELED") && reconciliationRequired);
        }

        boolean acceptsWrites() {
            return (status.equals("APPROVED") || status.equals("EXECUTING")) && !reconciliationRequired;
        }

        boolean needsResult() {
            return !isEnded() || reconciliationRequired;
        }

        boolean isEnded() {
            return TERMINAL.contains(status);
        }
    }

    record CommandOwner(long taskId, String siteOrigin) {
    }

    // 같은 폰의 claim을 한 줄로 세움. 다른 사용자의 기기면 false
    boolean lockDevice(long userId, long deviceId) {
        return jdbcClient.sql("SELECT id FROM devices WHERE id = ? AND user_id = ? FOR UPDATE")
            .params(deviceId, userId).query(Long.class).optional().isPresent();
    }

    Optional<TaskRow> lockTask(long taskId) {
        return jdbcClient.sql("""
                SELECT id, user_id, device_id, status, reconciliation_required FROM tasks WHERE id = ? FOR UPDATE
                """)
            .param(taskId)
            .query((rs, rowNum) -> new TaskRow(
                rs.getLong("id"), rs.getLong("user_id"), rs.getObject("device_id", Long.class),
                rs.getString("status"), rs.getBoolean("reconciliation_required")))
            .optional();
    }

    Optional<CommandOwner> findOwner(long commandId, long userId, long deviceId) {
        return jdbcClient.sql("""
                SELECT c.task_id, c.payload ->> '$.siteOrigin' AS site_origin
                FROM browser_commands c
                JOIN tasks t ON t.id = c.task_id
                JOIN devices d ON d.id = t.device_id AND d.user_id = t.user_id
                WHERE c.id = ? AND t.user_id = ? AND t.device_id = ?
                """)
            .params(commandId, userId, deviceId)
            .query((rs, rowNum) -> new CommandOwner(rs.getLong("task_id"), rs.getString("site_origin")))
            .optional();
    }

    // 승인된 최신 제안의 ID. 최신 제안이 승인된 것이 아니면 빈 값
    Optional<Long> findLatestApprovedPlanId(long taskId) {
        return jdbcClient.sql("""
                SELECT id FROM planned_actions
                WHERE task_id = ? AND status = 'APPROVED'
                  AND plan_version = (SELECT MAX(plan_version) FROM planned_actions WHERE task_id = ?)
                """)
            .params(taskId, taskId)
            .query(Long.class).optional();
    }

    // 명령이 가리키는 제안이 지금도 승인된 최신 버전이고 같은 사이트의 것인지
    boolean isLatestApproved(long plannedActionId, long taskId, int planVersion, String siteOrigin) {
        return jdbcClient.sql("""
                SELECT COUNT(*) FROM planned_actions a
                JOIN site_permissions s ON s.id = a.site_permission_id
                WHERE a.id = ? AND a.task_id = ? AND a.plan_version = ? AND s.site_origin = ?
                  AND a.status = 'APPROVED' AND a.approved_at IS NOT NULL
                  AND a.plan_version = (SELECT MAX(plan_version) FROM planned_actions WHERE task_id = ?)
                """)
            .params(plannedActionId, taskId, planVersion, siteOrigin, taskId)
            .query(Long.class).single() == 1;
    }
}
