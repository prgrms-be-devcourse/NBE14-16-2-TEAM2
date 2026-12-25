package com.hedge.browser.command;

import com.hedge.browser.permission.SiteWorkCanceller;
import com.hedge.task.EventOutcome;
import com.hedge.task.TaskStateService;
import com.hedge.task.TaskStatus;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 사이트 허용을 해제할 때 그 사이트에서 하던 작업, 제안, 명령을 멈춤
@Component
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
class SiteWorkCancelAdapter implements SiteWorkCanceller {

    private static final String FAIL_REASON = "SITE_REVOKED";
    private static final String NOTICE = "사이트 허용을 해제해서 멈췄어요.";
    private static final String UNKNOWN_NOTICE = " 사이트에 반영됐는지 확인하지 못했어요. 사이트에서 직접 확인해 주세요.";

    private final TaskStateService taskStateService;
    private final BrowserCommandRepository commandRepository;
    private final JdbcClient jdbcClient;

    @Override
    public void lockTasks(long userId, long siteId, String siteOrigin) {
        taskStateService.lockActive(userId);
    }

    @Override
    public boolean isExecuting(long userId, long siteId, String siteOrigin) {
        return jdbcClient.sql("""
                SELECT COUNT(*) FROM tasks t
                WHERE t.user_id = ?
                  AND (EXISTS (SELECT 1 FROM browser_commands c
                               WHERE c.task_id = t.id AND c.is_write AND c.status = 'SENT'
                                 AND c.payload ->> '$.siteOrigin' = ?)
                       OR ((t.status = 'EXECUTING' OR t.reconciliation_required)
                           AND EXISTS (SELECT 1 FROM planned_actions a
                                       WHERE a.task_id = t.id AND a.site_permission_id = ? AND a.status = 'APPROVED')))
                """)
            .params(userId, siteOrigin, siteId).query(Long.class).single() > 0;
    }

    // 이미 보낸 읽기만 있는 작업은 그대로 둠. 결과가 오면 화면 글을 지우고 저장하므로 루프가 허용되지 않은 사이트로 보고 이어 감
    @Override
    public void cancelPending(long userId, long siteId, String siteOrigin) {
        List<Long> taskIds = jdbcClient.sql("""
                SELECT t.id FROM tasks t
                WHERE t.user_id = ? AND t.status NOT IN ('COMPLETED', 'REJECTED', 'CANCELED', 'EXPIRED', 'FAILED')
                  AND (EXISTS (SELECT 1 FROM planned_actions a
                               WHERE a.task_id = t.id AND a.site_permission_id = ? AND a.status IN ('PENDING', 'APPROVED'))
                       OR EXISTS (SELECT 1 FROM browser_commands c
                                  WHERE c.task_id = t.id AND c.status = 'PENDING'
                                    AND c.payload ->> '$.siteOrigin' = ?))
                ORDER BY t.id
                """)
            .params(userId, siteId, siteOrigin).query(Long.class).list();
        if (taskIds.isEmpty()) {
            return;
        }
        lockPlansThenCommands(taskIds);
        Map<Long, String> notices = new LinkedHashMap<>();
        for (Long taskId : taskIds) {
            // lockTasks 뒤에 생겨 다른 요청이 잠근 작업은 기다리지 않음. 권한 행을 잠근 채 기다리면 교착됨
            if (!taskStateService.tryLock(taskId)) {
                taskStateService.cancelPlansAndRunAgain(taskId);
                continue;
            }
            // 제출한 뒤 사용자의 답을 기다리던 작업은 실행 중이 아니어도 반영됐을 수 있음
            boolean submitted = commandRepository.findByTaskIdOrderByCommandNo(taskId).stream()
                .anyMatch(BrowserCommand::mayHaveSubmitted);
            if (taskStateService.finish(taskId, TaskStatus.CANCELED, FAIL_REASON, null, submitted)
                == EventOutcome.ACCEPTED) {
                notices.put(taskId, submitted ? NOTICE + UNKNOWN_NOTICE : NOTICE);
            }
        }
        commandRepository.cancelBySite(taskIds, siteOrigin, Instant.now());
        notices.forEach(taskStateService::writeAgentText); // users는 마지막에 잠금
    }

    // 여러 작업을 하나씩 끝내면 앞 작업의 명령이나 users를 잠근 채 다음 작업의 제안을 기다리게 됨. 잠그지 못한 작업은 다른 요청이
    // 끝내고 있을 수 있어 교착되므로, 정해진 순서대로 제안을 모두 잠근 뒤 명령을 모두 잠그고 시작함
    private void lockPlansThenCommands(List<Long> taskIds) {
        for (String table : List.of("planned_actions", "browser_commands")) {
            for (Long taskId : taskIds) {
                jdbcClient.sql("SELECT id FROM " + table + " WHERE task_id = ? FOR UPDATE")
                    .param(taskId).query(Long.class).list();
            }
        }
    }
}
