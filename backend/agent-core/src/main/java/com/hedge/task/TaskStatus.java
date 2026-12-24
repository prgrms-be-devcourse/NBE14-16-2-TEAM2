package com.hedge.task;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

// 작업 상태 12개와 전환표. 원본은 docs/contracts/03-task-approval.md
public enum TaskStatus {
    RECEIVED,
    PLANNING,
    AWAITING_INPUT,
    AWAITING_APPROVAL,
    AWAITING_APP,
    APPROVED,
    EXECUTING,
    COMPLETED,
    REJECTED,
    CANCELED,
    EXPIRED,
    FAILED;

    private static final Set<TaskStatus> TERMINAL = EnumSet.of(COMPLETED, REJECTED, CANCELED, EXPIRED, FAILED);

    private static final Map<TaskStatus, Set<TaskStatus>> NEXT = new EnumMap<>(Map.of(
        RECEIVED, EnumSet.of(PLANNING),
        PLANNING, EnumSet.of(PLANNING, AWAITING_INPUT, AWAITING_APPROVAL, AWAITING_APP, COMPLETED),
        AWAITING_INPUT, EnumSet.of(PLANNING, EXPIRED),
        AWAITING_APPROVAL, EnumSet.of(APPROVED, REJECTED, EXPIRED),
        AWAITING_APP, EnumSet.of(PLANNING, EXECUTING, EXPIRED),
        APPROVED, EnumSet.of(EXECUTING, AWAITING_APP),
        EXECUTING, EnumSet.of(EXECUTING, PLANNING, AWAITING_INPUT, AWAITING_APP, COMPLETED)
    ));

    public boolean isTerminal() {
        return TERMINAL.contains(this);
    }

    // 끝난 작업은 어떤 상태로도 바뀌지 않음. 실패와 취소는 끝나지 않은 모든 상태에서 가능
    public boolean canMoveTo(TaskStatus next) {
        if (isTerminal()) {
            return false;
        }
        return next == FAILED || next == CANCELED || NEXT.get(this).contains(next);
    }

    // 워커가 진행권을 얻어도 되는 상태. APPROVED는 승인을 다시 확인해 EXECUTING이 된 뒤에 루프를 실행
    boolean isRunnable() {
        return this == RECEIVED || this == PLANNING || this == APPROVED || this == EXECUTING;
    }
}
