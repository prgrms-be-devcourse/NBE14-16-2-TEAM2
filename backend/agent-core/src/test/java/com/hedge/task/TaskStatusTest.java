package com.hedge.task;

import static org.assertj.core.api.Assertions.assertThat;

import com.hedge.task.queue.TaskRun;
import java.util.EnumSet;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;

class TaskStatusTest {

    @ParameterizedTest
    @EnumSource(names = {"COMPLETED", "REJECTED", "CANCELED", "EXPIRED", "FAILED"})
    @DisplayName("끝난 작업은 어떤 상태로도 바뀌지 않음")
    void terminalNeverMoves(TaskStatus terminal) {
        assertThat(terminal.isTerminal()).isTrue();
        assertThat(EnumSet.allOf(TaskStatus.class)).noneMatch(terminal::canMoveTo);
    }

    @ParameterizedTest
    @CsvSource({
        "RECEIVED, PLANNING, true",
        "RECEIVED, COMPLETED, false",
        "PLANNING, AWAITING_APPROVAL, true",
        "PLANNING, APPROVED, false",
        "PLANNING, EXECUTING, false",
        "AWAITING_INPUT, EXECUTING, false",
        "AWAITING_APPROVAL, EXECUTING, false",
        "AWAITING_APPROVAL, APPROVED, true",
        "APPROVED, EXECUTING, true",
        "APPROVED, COMPLETED, false",
        "PLANNING, EXPIRED, false",
        "AWAITING_APP, EXPIRED, true",
        "RECEIVED, CANCELED, true",
        "EXECUTING, FAILED, true"
    })
    @DisplayName("전환표에 있는 전환만 허용하고 승인을 건너뛸 수 없음")
    void followsTransitionTable(TaskStatus from, TaskStatus to, boolean allowed) {
        assertThat(from.canMoveTo(to)).isEqualTo(allowed);
    }

    @Test
    @DisplayName("같은 작업이라도 version이 다르면 큐 작업의 ID가 다름")
    void separatesRunsByVersion() {
        TaskRun run = new TaskRun(35, 4);

        assertThat(run.jobId()).isNotEqualTo(new TaskRun(35, 5).jobId());
        assertThat(TaskRun.parse(run.jobId())).isEqualTo(run);
    }
}
