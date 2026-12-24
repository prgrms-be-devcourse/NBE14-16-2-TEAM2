package com.hedge.worker;

import com.hedge.task.approval.ApprovalBrowser.Item;
import com.hedge.task.approval.ApprovalBrowser.Screen;
import com.hedge.task.approval.ApprovalBrowser.Target;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

// 테스트마다 새 사용자와 기기를 만들어 서로 섞이지 않게 함
record TaskFixtures(JdbcClient jdbcClient) {

    record Owner(long userId, long deviceId) {
    }

    Owner newOwner() {
        String email = UUID.randomUUID() + "@hedge.test";
        jdbcClient.sql("""
            INSERT INTO users (email, password_hash, created_at, updated_at)
            VALUES (?, '!', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).param(email).update();
        long userId = id("SELECT id FROM users WHERE email = ?", email);
        jdbcClient.sql("""
            INSERT INTO devices (user_id, install_id, created_at, updated_at)
            VALUES (?, ?, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(userId, UUID.randomUUID().toString()).update();
        return new Owner(userId, id("SELECT id FROM devices WHERE user_id = ?", userId));
    }

    long allowSite(long userId, String siteOrigin) {
        jdbcClient.sql("""
            INSERT INTO site_permissions (user_id, site_origin, status, allowed_at, created_at, updated_at)
            VALUES (?, ?, 'ALLOWED', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).params(userId, siteOrigin).update();
        return id("SELECT id FROM site_permissions WHERE user_id = ?", userId);
    }

    // 허용한 사이트의 신청서. 제출 버튼은 3번이고, target이 null이면 제출 대상을 확인할 수 없는 화면
    static Screen form(String url, String target, String... fields) {
        List<Item> items = new ArrayList<>();
        for (String field : fields) {
            items.add(new Item(items.size() + 1, "입력칸", field));
        }
        items.add(new Item(3, "버튼", "신청하기"));
        return new Screen(1, url, false, false,
            target == null ? List.of() : List.of(new Target(3, url, "POST", target)), items);
    }

    // 폰이 화면을 읽고 끝낸 명령
    long readScreen(long taskId) {
        jdbcClient.sql("""
            INSERT INTO browser_commands
                (task_id, command_no, type, is_write, payload, status, expires_at, completed_at, created_at)
            VALUES (?, 1, 'READ', FALSE, '{}', 'DONE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """).param(taskId).update();
        return id("SELECT id FROM browser_commands WHERE task_id = ?", taskId);
    }

    String status(long taskId) {
        return text("SELECT status FROM tasks WHERE id = ?", taskId);
    }

    String failReason(long taskId) {
        return text("SELECT fail_reason FROM tasks WHERE id = ?", taskId);
    }

    long version(long taskId) {
        return id("SELECT version FROM tasks WHERE id = ?", taskId);
    }

    int modelCalls(long taskId) {
        return (int) id("SELECT model_call_count FROM tasks WHERE id = ?", taskId);
    }

    boolean reconciliationRequired(long taskId) {
        return id("SELECT reconciliation_required FROM tasks WHERE id = ?", taskId) == 1;
    }

    int agentMessages(long taskId) {
        return (int) id("SELECT COUNT(*) FROM task_messages WHERE role = 'AGENT' AND task_id = ?", taskId);
    }

    int queued(long taskId) {
        return (int) id("SELECT COUNT(*) FROM scheduled_tasks WHERE task_name = 'agent-run' AND task_instance LIKE ?",
            taskId + ":%");
    }

    void setStatus(long taskId, String status) {
        jdbcClient.sql("UPDATE tasks SET status = ? WHERE id = ?").params(status, taskId).update();
    }

    private long id(String sql, Object param) {
        return jdbcClient.sql(sql).param(param).query(Long.class).single();
    }

    private String text(String sql, Object param) {
        return (String) jdbcClient.sql(sql).param(param).query().singleValue();
    }
}
