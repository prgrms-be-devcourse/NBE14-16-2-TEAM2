package com.hedge.task.queue;

import com.github.kagkarlsson.scheduler.task.TaskDescriptor;

// 작업 큐에 넣는 일의 이름표. api는 이 이름으로 등록하고 worker는 같은 이름의 처리 코드를 실행
public final class QueueJobs {

    // 에이전트 루프 한 번. ID는 TaskRun
    public static final TaskDescriptor<Void> AGENT_RUN = TaskDescriptor.of("agent-run");

    // api → DB → worker 연결 확인용 예제. 실제 작업이 생기면 삭제
    public static final TaskDescriptor<Void> SAMPLE = TaskDescriptor.of("sample");

    private QueueJobs() {
    }
}
