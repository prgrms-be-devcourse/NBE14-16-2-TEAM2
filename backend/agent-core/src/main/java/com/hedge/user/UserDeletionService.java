package com.hedge.user;

import com.hedge.common.error.BusinessException;
import java.util.List;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 사용자와 그 사용자의 데이터를 모두 삭제. 하나라도 실패하면 모두 되돌림.
 *
 * <p>user_id나 task_id가 있는 테이블을 추가하면 여기에도 추가해야 함. 빠뜨리면 외래 키 때문에 탈퇴가 실패함.
 * 모델 사용량(llm_usage_logs)은 월 예산을 계산하는 데 필요해 작업과의 연결만 끊고 남김. 큐에 남은 실행은 작업이 없으면
 * 아무 일도 하지 않아 그대로 둠.
 */
@Service
public class UserDeletionService {

    private static final String OF_USER_TASKS = " WHERE task_id IN (SELECT id FROM tasks WHERE user_id = ?)";

    private final JdbcClient jdbcClient;
    private final TransactionTemplate transactionTemplate;

    public UserDeletionService(JdbcClient jdbcClient, PlatformTransactionManager transactionManager) {
        this.jdbcClient = jdbcClient;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
        // 잠금을 기다리는 동안 커밋된 작업과 명령까지 보고 지움
        this.transactionTemplate.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    }

    /**
     * 이미 지운 사용자면 아무것도 하지 않음. 다른 트랜잭션 안에서 호출하면 안 됨. 잠금 순서를 지킬 수 없음.
     *
     * @throws BusinessException 실행 중이거나 결과를 확인하는 작업이 있으면 EXECUTION_IN_PROGRESS
     */
    public void delete(long userId) {
        try {
            transactionTemplate.executeWithoutResult(status -> deleteAll(userId));
        } catch (DataIntegrityViolationException e) {
            // 지우는 사이에 새로 등록한 기기나 그 기기의 작업이 남은 경우. 다시 하면 그것까지 잠그고 지움
            transactionTemplate.executeWithoutResult(status -> deleteAll(userId));
        }
    }

    private void deleteAll(long userId) {
        lock(userId);
        if (isExecuting(userId)) {
            throw new BusinessException(UserErrorCode.EXECUTION_IN_PROGRESS);
        }
        // 다른 행이 가리키는 행을 나중에 지움
        delete("browser_commands" + OF_USER_TASKS, userId);
        delete("planned_actions" + OF_USER_TASKS, userId);
        delete("task_messages WHERE user_id = ?", userId);
        delete("tasks WHERE user_id = ?", userId);
        for (String table : List.of("site_permissions", "watches", "schedules", "command_receipts", "devices")) {
            delete(table + " WHERE user_id = ?", userId);
        }
        delete("users WHERE id = ?", userId);
    }

    // 다른 요청과 같이 기기 → 작업(ID가 작은 것부터 하나씩) → 사이트 권한 순서. 기기를 잠근 동안에는 새 작업을 만들거나 명령을 받지 못함
    // 끝난 작업에도 폰의 늦은 결과가 올 수 있어 모두 잠금. 제안과 명령은 작업을 잠근 뒤에만 바뀌므로 따로 잠그지 않음
    private void lock(long userId) {
        lockEach("devices", userId);
        lockEach("tasks", userId);
        lockEach("site_permissions", userId);
    }

    private void lockEach(String table, long userId) {
        jdbcClient.sql("SELECT id FROM " + table + " WHERE user_id = ? ORDER BY id").param(userId)
            .query(Long.class).list()
            .forEach(id -> jdbcClient.sql("SELECT id FROM " + table + " WHERE id = ? FOR UPDATE").param(id)
                .query(Long.class).optional());
    }

    // 이미 끝난 작업은 반영 여부를 확인하지 못했어도 막지 않음. 끝난 뒤에는 확인을 마칠 방법이 없어 영영 탈퇴하지 못하게 됨
    private boolean isExecuting(long userId) {
        return jdbcClient.sql("""
                SELECT COUNT(*) FROM tasks
                WHERE user_id = ? AND (status = 'EXECUTING' OR reconciliation_required)
                  AND status NOT IN ('COMPLETED', 'REJECTED', 'CANCELED', 'EXPIRED', 'FAILED')
                """)
            .param(userId).query(Long.class).single() > 0;
    }

    private void delete(String target, long userId) {
        jdbcClient.sql("DELETE FROM " + target).param(userId).update();
    }
}
