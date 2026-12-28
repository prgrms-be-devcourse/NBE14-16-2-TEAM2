package com.hedge.task;

import com.hedge.agent.loop.ToolStep;
import com.hedge.agent.tool.AskCall;
import com.hedge.agent.tool.ToolResult;
import com.hedge.agent.tool.UserReply;
import com.hedge.task.approval.ApprovalPlans;
import com.hedge.task.approval.PlanCard;
import com.hedge.task.approval.PlanSnapshot;
import com.hedge.task.approval.ResultCard;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

// 승인 서비스가 제안을 저장하고 읽는 통로이자, 승인한 제안을 루프의 기록으로 되살리는 곳
@Component
@RequiredArgsConstructor
class ApprovalPlanAdapter implements ApprovalPlans, ToolHistorySource {

    // 앱 설정이 바뀌어도 저장한 카드를 같은 방식으로 읽도록 따로 만듦
    private static final JsonMapper JSON = JsonMapper.builder().build();

    // 카드는 제안과 같은 트랜잭션에서 버전마다 하나만 저장됨
    private static final String SELECT = """
        SELECT p.id, p.plan_version, p.status, p.approved_at, p.site_permission_id, p.target_url, p.title,
               p.input_values, p.reason, m.content, m.payload
        FROM planned_actions p
        LEFT JOIN task_messages m ON m.task_id = p.task_id AND m.type = 'PLAN'
                                 AND m.payload ->> '$.planVersion' = p.plan_version
        WHERE p.task_id = ?
        """;

    private final PlannedActionRepository plannedActionRepository;
    private final JdbcClient jdbcClient;

    private record Row(StoredPlan plan, String content) {
    }

    // 엔티티로 읽으면 UPDATE하기 전의 상태를 다시 볼 수 있어 SQL로 읽음
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<StoredPlan> findLatest(long taskId) {
        return jdbcClient.sql(SELECT + " ORDER BY p.plan_version DESC LIMIT 1")
            .param(taskId).query((rs, rowNum) -> toRow(rs)).optional().map(Row::plan);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void save(
        long taskId, int planVersion, PlanSnapshot snapshot, String title, List<AskCall.Field> fields, String reason
    ) {
        plannedActionRepository.saveAndFlush(new PlannedAction(taskId, planVersion, snapshot, title, fields, reason));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void supersede(long taskId) {
        plannedActionRepository.supersede(taskId);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean approve(long planId, Instant approvedAt) {
        return plannedActionRepository.approve(planId, approvedAt) == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean finish(long planId, ResultCard result, Instant executedAt) {
        return plannedActionRepository.finish(
            planId, PlanStatus.valueOf(result.status().name()), result, executedAt) == 1;
    }

    // 승인받은 PLAN만 끝난 도구 호출. 새 제안으로 바뀐 이전 승인도 있었던 일이므로 순서대로 넣음
    // 거절하면 작업이 끝나 루프를 다시 실행하지 않으므로 기록도 없음. 다른 카드의 답은 CardAnswerHistory
    @Override
    public List<CompletedStep> findCompleted(long taskId) {
        return jdbcClient.sql(SELECT + " AND p.approved_at IS NOT NULL ORDER BY p.plan_version")
            .param(taskId).query((rs, rowNum) -> toRow(rs)).list().stream()
            .filter(row -> row.plan().card() != null)
            .map(row -> new CompletedStep(row.plan().approvedAt(), new ToolStep(
                toCall(row), ToolResult.success(new UserReply(UserReply.Type.APPROVED, null)))))
            .toList();
    }

    private static AskCall toCall(Row row) {
        StoredPlan plan = row.plan();
        return AskCall.plan(
            row.content(), plan.title(), plan.fields(), plan.card().target(), plan.card().snapshot().submitNo(),
            plan.reason());
    }

    private static Row toRow(ResultSet rs) throws SQLException {
        LocalDateTime approvedAt = rs.getObject("approved_at", LocalDateTime.class); // DB의 시각은 모두 UTC
        String card = rs.getString("payload");
        return new Row(new StoredPlan(
            rs.getLong("id"), rs.getInt("plan_version"), rs.getString("status"),
            approvedAt == null ? null : approvedAt.toInstant(ZoneOffset.UTC), rs.getLong("site_permission_id"),
            rs.getString("target_url"), rs.getString("title"),
            JSON.readValue(rs.getString("input_values"), new TypeReference<List<AskCall.Field>>() { }),
            rs.getString("reason"), card == null ? null : JSON.readValue(card, PlanCard.class)), rs.getString("content"));
    }
}
