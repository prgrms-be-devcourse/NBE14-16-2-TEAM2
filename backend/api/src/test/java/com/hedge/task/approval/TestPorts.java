package com.hedge.task.approval;

import com.github.kagkarlsson.scheduler.SchedulerClient;
import com.hedge.agent.tool.AskCall;
import com.hedge.task.queue.QueueJobs;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

// HEDGEV2-17, 18, 21이 연결되기 전 테스트에서만 쓰는 구현. 화면만 메모리에 두고 나머지는 실제 테이블과 큐를 사용
@TestConfiguration
class TestPorts {

    static final AtomicBoolean QUEUE_FAILS = new AtomicBoolean();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Bean
    @Primary
    ApprovalTasks approvalTasks(JdbcTemplate jdbc, SchedulerClient queue) {
        return new JdbcTasks(jdbc, queue);
    }

    @Bean
    @Primary
    ApprovalPlans approvalPlans(JdbcTemplate jdbc) {
        return new JdbcPlans(jdbc);
    }

    @Bean
    @Primary
    ApprovalSites approvalSites(JdbcTemplate jdbc) {
        return new JdbcSites(jdbc);
    }

    @Bean
    @Primary
    FakeBrowser approvalBrowser() {
        return new FakeBrowser();
    }

    static class FakeBrowser implements ApprovalBrowser {

        Screen screen;
        boolean submitted;
        Outcome outcome = Outcome.UNKNOWN;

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
    }

    record JdbcSites(JdbcTemplate jdbc) implements ApprovalSites {

        private static final Pattern ORIGIN = Pattern.compile("(https?://[a-z0-9.-]+(?::[0-9]+)?)(?:[/?#].*)?");

        @Override
        public Optional<String> originOf(String url) {
            Matcher matcher = ORIGIN.matcher(url == null ? "" : url);
            return matcher.matches() ? Optional.of(matcher.group(1)) : Optional.empty();
        }

        @Override
        public Optional<Long> findAllowedId(long userId, String siteOrigin) {
            return jdbc.queryForList("""
                SELECT id FROM site_permissions
                WHERE user_id = ? AND site_origin = ? AND status = 'ALLOWED' FOR SHARE
                """, Long.class, userId, siteOrigin).stream().findFirst();
        }
    }

    record JdbcPlans(JdbcTemplate jdbc) implements ApprovalPlans {

        @Override
        public Optional<StoredPlan> findLatest(long taskId) {
            return jdbc.query("""
                SELECT p.*, (SELECT m.payload FROM task_messages m
                             WHERE m.task_id = p.task_id AND m.type = 'PLAN'
                               AND m.payload ->> '$.planVersion' = p.plan_version) AS card
                FROM planned_actions p WHERE p.task_id = ? ORDER BY p.plan_version DESC LIMIT 1
                """, (rs, rowNum) -> toPlan(rs), taskId).stream().findFirst();
        }

        private StoredPlan toPlan(ResultSet rs) throws SQLException {
            Timestamp approvedAt = rs.getTimestamp("approved_at");
            String card = rs.getString("card");
            return new StoredPlan(
                rs.getLong("id"), rs.getInt("plan_version"), rs.getString("status"),
                approvedAt == null ? null : approvedAt.toInstant(), rs.getLong("site_permission_id"),
                rs.getString("target_url"), rs.getString("title"),
                JSON.readValue(rs.getString("input_values"), new TypeReference<List<AskCall.Field>>() { }),
                rs.getString("reason"), card == null ? null : JSON.readValue(card, PlanCard.class));
        }

        @Override
        public void save(
            long taskId, int planVersion, PlanSnapshot snapshot, String title, List<AskCall.Field> fields, String reason
        ) {
            jdbc.update("""
                INSERT INTO planned_actions (task_id, site_permission_id, plan_version, target_url, title, input_values,
                                             reason, status, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', NOW(6))
                """, taskId, snapshot.sitePermissionId(), planVersion, snapshot.targetUrl(), title,
                JSON.writeValueAsString(fields), reason);
        }

        @Override
        public void supersede(long taskId) {
            jdbc.update("""
                UPDATE planned_actions SET status = 'SUPERSEDED' WHERE task_id = ? AND status IN ('PENDING', 'APPROVED')
                """, taskId);
        }

        @Override
        public boolean approve(long planId, Instant approvedAt) {
            return jdbc.update("""
                UPDATE planned_actions SET status = 'APPROVED', approved_at = ? WHERE id = ? AND status = 'PENDING'
                """, Timestamp.from(approvedAt), planId) == 1;
        }

        @Override
        public boolean finish(long planId, ResultCard result, Instant executedAt) {
            return jdbc.update("""
                UPDATE planned_actions SET status = ?, result = ?, executed_at = ? WHERE id = ? AND status = 'APPROVED'
                """, result.status().name(), JSON.writeValueAsString(result), Timestamp.from(executedAt), planId) == 1;
        }
    }

    record JdbcTasks(JdbcTemplate jdbc, SchedulerClient queue) implements ApprovalTasks {

        @Override
        public boolean lockDevice(long userId, long deviceId) {
            return !jdbc.queryForList(
                "SELECT id FROM devices WHERE id = ? AND user_id = ? FOR SHARE", Long.class, deviceId, userId).isEmpty();
        }

        @Override
        public Optional<LockedTask> lock(long taskId) {
            return jdbc.query("SELECT * FROM tasks WHERE id = ? FOR UPDATE", (rs, rowNum) -> {
                Timestamp expiresAt = rs.getTimestamp("expires_at");
                return new LockedTask(
                    rs.getLong("id"), rs.getLong("user_id"), rs.getObject("device_id", Long.class),
                    rs.getString("status"), rs.getLong("version"), expiresAt == null ? null : expiresAt.toInstant(),
                    rs.getBoolean("reconciliation_required"));
            }, taskId).stream().findFirst();
        }

        @Override
        public List<String> findUserTexts(long taskId) {
            return jdbc.queryForList(
                "SELECT content FROM task_messages WHERE task_id = ? AND role = 'USER'", String.class, taskId);
        }

        @Override
        public void awaitApproval(long taskId, String content, PlanCard card, Instant expiresAt) {
            write(taskId, "PLAN", content, card);
            move(taskId, "PLANNING", "AWAITING_APPROVAL");
            jdbc.update("UPDATE tasks SET expires_at = ? WHERE id = ?", Timestamp.from(expiresAt), taskId);
        }

        @Override
        public void handOff(long taskId, String content, AskCall.HandoffReason reason, String siteOrigin) {
            write(taskId, "HANDOFF", content, Map.of("reason", reason, "siteOrigin", siteOrigin));
            move(taskId, "PLANNING", "AWAITING_INPUT");
        }

        @Override
        public void approve(long taskId, long deviceId) {
            move(taskId, "AWAITING_APPROVAL", "APPROVED");
            jdbc.update("UPDATE tasks SET device_id = COALESCE(device_id, ?) WHERE id = ?", deviceId, taskId);
            long version = jdbc.queryForObject("SELECT version FROM tasks WHERE id = ?", Long.class, taskId);
            queue.scheduleIfNotExists(
                QueueJobs.SAMPLE.instance(taskId + ":" + version).scheduledTo(Instant.now()));
            if (QUEUE_FAILS.get()) {
                throw new IllegalStateException("queue failed");
            }
        }

        @Override
        public void startExecution(long taskId) {
            jdbc.update("UPDATE tasks SET status = 'EXECUTING' WHERE id = ? AND status = 'APPROVED'", taskId);
        }

        @Override
        public void finish(long taskId, String content, ResultCard card) {
            write(taskId, "RESULT", content, card);
            jdbc.update("UPDATE tasks SET reconciliation_required = FALSE WHERE id = ?", taskId);
            move(taskId, "EXECUTING", card.status() == AskCall.Status.DONE ? "COMPLETED" : "FAILED");
        }

        @Override
        public void holdForReconciliation(long taskId, String text) {
            write(taskId, "TEXT", text, null);
            jdbc.update("UPDATE tasks SET reconciliation_required = TRUE, version = version + 1 WHERE id = ?", taskId);
        }

        private void move(long taskId, String from, String to) {
            if (jdbc.update("""
                UPDATE tasks SET status = ?, version = version + 1, pending_message_id = NULL, expires_at = NULL
                WHERE id = ? AND status = ?
                """, to, taskId, from) != 1) {
                throw new IllegalStateException(from + " -> " + to);
            }
        }

        private void write(long taskId, String type, String content, Object payload) {
            jdbc.update("""
                INSERT INTO task_messages (user_id, task_id, role, type, content, payload, created_at)
                SELECT user_id, id, 'AGENT', ?, ?, ?, NOW(6) FROM tasks WHERE id = ?
                """, type, content, payload == null ? null : JSON.writeValueAsString(payload), taskId);
        }
    }
}
