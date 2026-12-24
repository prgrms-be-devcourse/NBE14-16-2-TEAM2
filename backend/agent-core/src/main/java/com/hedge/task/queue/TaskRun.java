package com.hedge.task.queue;

/**
 * 큐에 넣은 에이전트 루프 한 번. 작업 번호만으로 등록하면 실행 중에 온 다음 사건이 같은 ID라서 등록되지 않으므로
 * tasks.version을 함께 넣어 구분함.
 */
public record TaskRun(long taskId, long version) {

    public String jobId() {
        return taskId + ":" + version;
    }

    public static TaskRun parse(String jobId) {
        String[] parts = jobId.split(":");
        return new TaskRun(Long.parseLong(parts[0]), Long.parseLong(parts[1]));
    }
}
