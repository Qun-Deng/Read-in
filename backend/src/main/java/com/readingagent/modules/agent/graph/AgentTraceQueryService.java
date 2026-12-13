package com.readingagent.modules.agent.graph;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.AgentMetricsVO.NodeMetricVO;
import com.readingagent.modules.agent.graph.AgentRunVO.AgentRunStepVO;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Read-only query and metrics service over agent_runs & agent_run_steps. */
@Service
public class AgentTraceQueryService {
    private static final int DEFAULT_LIMIT = 20;
    private static final int MAX_LIMIT = 50;
    private static final int DEFAULT_DAYS = 30;
    private static final int MAX_DAYS = 90;

    private final NamedParameterJdbcTemplate jdbc;

    public AgentTraceQueryService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional(readOnly = true)
    public List<AgentRunVO> listRecentRuns(Integer requestedLimit) {
        long userId = currentUser();
        int limit = requestedLimit == null ? DEFAULT_LIMIT : Math.max(1, Math.min(requestedLimit, MAX_LIMIT));
        List<RunRow> runs = jdbc.query("""
                SELECT id, session_id, request_id, agent_name, mode, status,
                       tool_calls, reflection_rounds, evidence_count, duration_ms,
                       error_message, created_at, finished_at
                FROM agent_runs
                WHERE user_id = :userId
                ORDER BY created_at DESC, id DESC
                LIMIT :limit
                """, new MapSqlParameterSource("userId", userId).addValue("limit", limit),
                (rs, i) -> mapRun(rs));
        if (runs.isEmpty()) {
            return List.of();
        }
        Map<Long, List<AgentRunStepVO>> stepsByRun = loadSteps(userId, runs.stream().map(RunRow::id).toList());
        return runs.stream()
                .map(row -> toVo(row, stepsByRun.getOrDefault(row.id(), List.of())))
                .toList();
    }

    /**
     * Latest run steps per client request id for one conversation, used to replay traces in history.
     */
    @Transactional(readOnly = true)
    public Map<UUID, List<AgentRunStepVO>> stepsByRequest(long userId, long sessionId) {
        List<RunRef> runs = jdbc.query("""
                SELECT id, request_id
                FROM agent_runs
                WHERE user_id = :userId AND session_id = :sessionId AND request_id IS NOT NULL
                ORDER BY id ASC
                """, new MapSqlParameterSource("userId", userId).addValue("sessionId", sessionId),
                (rs, i) -> new RunRef(rs.getLong("id"), rs.getObject("request_id", UUID.class)));
        if (runs.isEmpty()) {
            return Map.of();
        }
        Map<UUID, Long> latestRunByRequest = new HashMap<>();
        for (RunRef run : runs) {
            latestRunByRequest.put(run.requestId(), run.id());
        }
        Map<Long, List<AgentRunStepVO>> stepsByRun = loadSteps(userId, List.copyOf(latestRunByRequest.values()));
        Map<UUID, List<AgentRunStepVO>> result = new HashMap<>();
        latestRunByRequest.forEach((requestId, runId) ->
                result.put(requestId, stepsByRun.getOrDefault(runId, List.of()).stream()
                        .filter(step -> isReplayableStep(step.nodeName()))
                        .toList()));
        return result;
    }

    /** Keep replayed traces aligned with the live SSE trace, which hides internal graph nodes. */
    static boolean isReplayableStep(String nodeName) {
        return nodeName != null
                && !"resolve_scope".equals(nodeName)
                && !"hydrate_context".equals(nodeName);
    }

    @Transactional(readOnly = true)
    public AgentRunVO getRun(long runId) {        long userId = currentUser();
        List<RunRow> runs = jdbc.query("""
                SELECT id, session_id, request_id, agent_name, mode, status,
                       tool_calls, reflection_rounds, evidence_count, duration_ms,
                       error_message, created_at, finished_at
                FROM agent_runs
                WHERE id = :runId AND user_id = :userId
                """, new MapSqlParameterSource("userId", userId).addValue("runId", runId),
                (rs, i) -> mapRun(rs));
        if (runs.isEmpty()) {
            throw new BusinessException(404, "Agent run not found");
        }
        RunRow row = runs.getFirst();
        Map<Long, List<AgentRunStepVO>> stepsByRun = loadSteps(userId, List.of(row.id()));
        return toVo(row, stepsByRun.getOrDefault(row.id(), List.of()));
    }

    @Transactional(readOnly = true)
    public AgentMetricsVO metrics(Integer requestedDays) {
        long userId = currentUser();
        int days = requestedDays == null ? DEFAULT_DAYS : Math.max(1, Math.min(requestedDays, MAX_DAYS));
        var params = new MapSqlParameterSource("userId", userId).addValue("days", days);

        Map<String, Object> summary = jdbc.queryForMap("""
                SELECT COUNT(*) AS total_runs,
                       COUNT(*) FILTER (WHERE status = 'COMPLETED') AS completed_runs,
                       COUNT(*) FILTER (WHERE status = 'FAILED') AS failed_runs,
                       COALESCE(AVG(duration_ms), 0) AS avg_duration_ms,
                       COALESCE(PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY duration_ms), 0) AS p95_duration_ms,
                       COALESCE(AVG(tool_calls), 0) AS avg_tool_calls,
                       COUNT(*) FILTER (WHERE reflection_rounds > 0) AS reflected_runs
                FROM agent_runs
                WHERE user_id = :userId
                  AND created_at >= CURRENT_TIMESTAMP - make_interval(days => :days)
                """, params);

        long total = ((Number) summary.get("total_runs")).longValue();
        long completed = ((Number) summary.get("completed_runs")).longValue();
        long failed = ((Number) summary.get("failed_runs")).longValue();
        long reflected = ((Number) summary.get("reflected_runs")).longValue();
        double successRate = total == 0 ? 0.0 : round4((double) completed / total);
        double reflectionRate = total == 0 ? 0.0 : round4((double) reflected / total);

        List<NodeMetricVO> nodeMetrics = jdbc.query("""
                SELECT s.node_name,
                       COUNT(*) AS invocations,
                       COALESCE(AVG(s.duration_ms), 0) AS avg_duration_ms,
                       COALESCE(PERCENTILE_CONT(0.95) WITHIN GROUP (ORDER BY s.duration_ms), 0) AS p95_duration_ms
                FROM agent_run_steps s
                JOIN agent_runs r ON r.id = s.run_id AND r.user_id = s.user_id
                WHERE s.user_id = :userId
                  AND r.created_at >= CURRENT_TIMESTAMP - make_interval(days => :days)
                GROUP BY s.node_name
                ORDER BY invocations DESC, s.node_name ASC
                """, params, (rs, i) -> new NodeMetricVO(
                rs.getString("node_name"),
                rs.getLong("invocations"),
                round2(rs.getDouble("avg_duration_ms")),
                round2(rs.getDouble("p95_duration_ms"))));

        return new AgentMetricsVO(
                days,
                total,
                completed,
                failed,
                successRate,
                round2(((Number) summary.get("avg_duration_ms")).doubleValue()),
                round2(((Number) summary.get("p95_duration_ms")).doubleValue()),
                round2(((Number) summary.get("avg_tool_calls")).doubleValue()),
                reflectionRate,
                nodeMetrics);
    }

    private Map<Long, List<AgentRunStepVO>> loadSteps(long userId, List<Long> runIds) {
        Map<Long, List<AgentRunStepVO>> steps = new HashMap<>();
        jdbc.query("""
                SELECT run_id, step_index, node_name, summary, duration_ms, created_at
                FROM agent_run_steps
                WHERE user_id = :userId AND run_id IN (:runIds)
                ORDER BY run_id ASC, step_index ASC
                """, new MapSqlParameterSource("userId", userId).addValue("runIds", runIds), rs -> {
            steps.computeIfAbsent(rs.getLong("run_id"), ignored -> new ArrayList<>())
                    .add(new AgentRunStepVO(
                            rs.getInt("step_index"),
                            rs.getString("node_name"),
                            rs.getString("summary"),
                            rs.getInt("duration_ms"),
                            rs.getObject("created_at", OffsetDateTime.class)));
        });
        return steps;
    }

    private static RunRow mapRun(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RunRow(
                rs.getLong("id"),
                rs.getObject("session_id") == null ? null : rs.getLong("session_id"),
                rs.getObject("request_id", UUID.class),
                rs.getString("agent_name"),
                rs.getString("mode"),
                rs.getString("status"),
                rs.getInt("tool_calls"),
                rs.getInt("reflection_rounds"),
                rs.getInt("evidence_count"),
                rs.getInt("duration_ms"),
                rs.getString("error_message"),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getObject("finished_at", OffsetDateTime.class));
    }

    private static AgentRunVO toVo(RunRow row, List<AgentRunStepVO> steps) {
        return new AgentRunVO(
                row.id(),
                row.sessionId(),
                row.requestId(),
                row.agentName(),
                row.mode(),
                row.status(),
                row.toolCalls(),
                row.reflectionRounds(),
                row.evidenceCount(),
                row.durationMs(),
                row.errorMessage(),
                row.createdAt(),
                row.finishedAt(),
                steps);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static double round4(double value) {
        return Math.round(value * 10000.0) / 10000.0;
    }

    private static long currentUser() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    private record RunRow(
            Long id,
            Long sessionId,
            UUID requestId,
            String agentName,
            String mode,
            String status,
            int toolCalls,
            int reflectionRounds,
            int evidenceCount,
            int durationMs,
            String errorMessage,
            OffsetDateTime createdAt,
            OffsetDateTime finishedAt) {
    }

    private record RunRef(Long id, UUID requestId) {
    }
}
