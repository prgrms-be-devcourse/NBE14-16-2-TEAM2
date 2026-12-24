package com.hedge.browser.permission;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * 17~19번이 연결되기 전에 해제의 잠금 순서와 취소 범위를 실제 DB로 확인하려고 둔 테스트용 구현.
 * 실제 구현은 SQL을 직접 쓰지 않고 각 티켓의 서비스를 불러야 하고, 작업 상태를 바꾸는 일도 거기서 함.
 */
class JdbcSiteWorkCanceller implements SiteWorkCanceller {

    private final JdbcTemplate jdbcTemplate;

    volatile long tasksLockedAt; // 작업을 모두 잠근 때(System.nanoTime)
    volatile RuntimeException failureAfterPlans; // 제안만 취소하고 실패하는 상황

    JdbcSiteWorkCanceller(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void lockTasks(long userId, long siteId, String siteOrigin) {
        List<Long> taskIds = jdbcTemplate.queryForList("""
            SELECT id FROM tasks
            WHERE user_id = ?
              AND (status NOT IN ('COMPLETED', 'REJECTED', 'CANCELED', 'EXPIRED', 'FAILED')
                   OR (status = 'CANCELED' AND reconciliation_required))
            ORDER BY id
            """, Long.class, userId);
        for (Long taskId : taskIds) {
            jdbcTemplate.queryForList("SELECT id FROM tasks WHERE id = ? FOR UPDATE", Long.class, taskId);
        }
        tasksLockedAt = System.nanoTime();
    }

    @Override
    public boolean isExecuting(long userId, long siteId, String siteOrigin) {
        return jdbcTemplate.queryForObject("""
            SELECT COUNT(*) FROM tasks t
            WHERE t.user_id = ?
              AND (EXISTS (SELECT 1 FROM browser_commands c
                           WHERE c.task_id = t.id AND c.is_write AND c.status = 'SENT'
                             AND c.payload ->> '$.siteOrigin' = ?)
                   OR ((t.status = 'EXECUTING' OR t.reconciliation_required)
                       AND EXISTS (SELECT 1 FROM planned_actions a
                                   WHERE a.task_id = t.id AND a.site_permission_id = ? AND a.status = 'APPROVED')))
            """, Long.class, userId, siteOrigin, siteId) > 0;
    }

    @Override
    public void cancelPending(long userId, long siteId, String siteOrigin) {
        jdbcTemplate.update("""
            UPDATE planned_actions a JOIN tasks t ON t.id = a.task_id
            SET a.status = 'CANCELED'
            WHERE t.user_id = ? AND a.site_permission_id = ? AND a.status IN ('PENDING', 'APPROVED')
            """, userId, siteId);
        if (failureAfterPlans != null) {
            throw failureAfterPlans;
        }
        jdbcTemplate.update("""
            UPDATE browser_commands c JOIN tasks t ON t.id = c.task_id
            SET c.status = 'CANCELED', c.completed_at = UTC_TIMESTAMP(6), c.error_code = 'SITE_NOT_ALLOWED'
            WHERE t.user_id = ? AND c.status = 'PENDING' AND c.payload ->> '$.siteOrigin' = ?
            """, userId, siteOrigin);
    }
}
