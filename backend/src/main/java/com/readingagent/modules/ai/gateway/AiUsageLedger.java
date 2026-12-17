package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Persists per-invocation AI Gateway usage/cost records into {@code ai_usage_events},
 * emits Micrometer metrics, and serves budget & observability queries.
 */
@Service
public class AiUsageLedger {
    private static final Logger log = LoggerFactory.getLogger(AiUsageLedger.class);
    private static final BigDecimal ONE_MILLION = new BigDecimal("1000000");

    public enum CallType {
        CHAT,
        CHAT_STREAM,
        EMBEDDING
    }

    public enum CallStatus {
        SUCCESS,
        FAILED,
        BUDGET_BLOCKED,
        CIRCUIT_OPEN,
        CANCELLED
    }

    public record UsageEvent(
            Long userId,
            Long runId,
            Long sessionId,
            UUID requestId,
            String taskKind,
            AiPhase phase,
            CallType callType,
            String provider,
            String model,
            boolean byok,
            boolean fallbackUsed,
            CallStatus status,
            TokenUsage usage,
            BigDecimal costUsd,
            long latencyMs,
            Long firstTokenMs,
            String errorCode) {
    }

    public record SpendTotals(long totalTokens, BigDecimal totalCostUsd) {
        public static SpendTotals zero() {
            return new SpendTotals(0L, BigDecimal.ZERO);
        }
    }

    public record BreakdownRowVO(
            String key,
            long calls,
            long totalTokens,
            BigDecimal totalCostUsd,
            double avgLatencyMs) {
    }

    public record AiUsageSummaryVO(
            int windowDays,
            long totalCalls,
            long successCalls,
            long failedCalls,
            long budgetBlockedCalls,
            long fallbackCalls,
            long promptTokens,
            long completionTokens,
            long totalTokens,
            BigDecimal totalCostUsd,
            long actualUsageCalls,
            long estimatedUsageCalls,
            long unknownUsageCalls,
            double avgLatencyMs,
            Double avgFirstTokenMs,
            List<BreakdownRowVO> byPhase,
            List<BreakdownRowVO> byModel,
            List<BreakdownRowVO> byTaskKind) {
    }

    public record AiUsageEventVO(
            long id,
            Long runId,
            String taskKind,
            String phase,
            String callType,
            String provider,
            String model,
            boolean byok,
            boolean fallbackUsed,
            String status,
            String usageSource,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            BigDecimal costUsd,
            int latencyMs,
            Integer firstTokenMs,
            String errorCode,
            OffsetDateTime createdAt) {
    }

    public record AiRunUsageVO(
            long runId,
            long totalCalls,
            long foregroundCalls,
            long backgroundCalls,
            long promptTokens,
            long completionTokens,
            long totalTokens,
            BigDecimal totalCostUsd,
            BigDecimal foregroundCostUsd,
            BigDecimal backgroundCostUsd,
            List<AiUsageEventVO> events) {
    }

    public record RunQuickSummary(
            String model,
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            BigDecimal totalCostUsd,
            boolean fallbackUsed) {
    }

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final MeterRegistry meterRegistry;

    @Autowired
    public AiUsageLedger(JdbcTemplate jdbc, Optional<MeterRegistry> meterRegistry) {
        this.jdbc = jdbc;
        this.namedJdbc = jdbc == null ? null : new NamedParameterJdbcTemplate(jdbc);
        this.meterRegistry = meterRegistry == null ? null : meterRegistry.orElse(null);
    }

    public void record(UsageEvent event) {
        persist(event, null);
    }

    void persist(UsageEvent event, UUID callId) {
        if (event == null) {
            return;
        }
        TokenUsage usage = event.usage() == null ? TokenUsage.unknown() : event.usage();
        String taskKind = truncate(event.taskKind(), 48, AiCallContext.DEFAULT_TASK_KIND);
        AiPhase phase = event.phase() == null ? AiPhase.OTHER : event.phase();
        String provider = truncate(event.provider(), 64, "system");
        String model = truncate(event.model(), 128, "unknown");
        int latencyMs = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, event.latencyMs()));
        Integer firstTokenMs = event.firstTokenMs() == null
                ? null
                : (int) Math.min(Integer.MAX_VALUE, Math.max(0L, event.firstTokenMs()));

        log.debug("AI call requestId={} sessionId={} runId={} phase={} status={} usage={} cost={} elapsedMs={}",
                event.requestId(), event.sessionId(), event.runId(), phase, event.status(), usage.source(),
                event.costUsd() == null ? "UNKNOWN" : "PRICED", latencyMs);
        emitMetrics(taskKind, phase, event.callType(), provider, model, event.status(),
                event.fallbackUsed(), usage, event.costUsd());

        if (jdbc == null) {
            return;
        }
        try {
            jdbc.update("""
                    INSERT INTO ai_usage_events (
                        user_id, run_id, session_id, request_id, task_kind, phase, call_type,
                        provider, model, byok, fallback_used, status, usage_source,
                        prompt_tokens, completion_tokens, total_tokens, cost_usd,
                        latency_ms, first_token_ms, error_code, call_id
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                    """,
                    event.userId(),
                    event.runId(),
                    event.sessionId(),
                    event.requestId(),
                    taskKind,
                    phase.name(),
                    event.callType().name(),
                    provider,
                    model,
                    event.byok(),
                    event.fallbackUsed(),
                    event.status().name(),
                    usage.source().name(),
                    usage.promptTokens(),
                    usage.completionTokens(),
                    usage.totalTokens(),
                    event.costUsd(),
                    latencyMs,
                    firstTokenMs,
                    truncate(event.errorCode(), 64, null), callId);
        } catch (RuntimeException exception) {
            if (callId != null) throw exception;
            log.warn("AI usage not persisted requestId={} sessionId={} runId={} phase={} status={} cause={}",
                    event.requestId(), event.sessionId(), event.runId(), phase, event.status(),
                    exception.getClass().getSimpleName());
        }
    }

    public SpendTotals userSpendSince(long userId, Instant sinceUtc, boolean excludeByok) {
        if (jdbc == null) {
            return SpendTotals.zero();
        }
        try {
            return jdbc.queryForObject("""
                    SELECT COALESCE(SUM(COALESCE(total_tokens, 0)), 0) AS tokens,
                           COALESCE(SUM(COALESCE(cost_usd, 0)), 0) AS cost_usd
                    FROM ai_usage_events
                    WHERE user_id = ?
                      AND status = 'SUCCESS'
                      AND created_at >= ?
                      AND (? = FALSE OR byok = FALSE)
                    """, (rs, i) -> new SpendTotals(
                    rs.getLong("tokens"),
                    nonNullCost(rs.getBigDecimal("cost_usd"))),
                    userId,
                    OffsetDateTime.ofInstant(sinceUtc, java.time.ZoneOffset.UTC),
                    excludeByok);
        } catch (RuntimeException exception) {
            log.warn("AI budget unavailable scope=user fallback=zero cause={}", exception.getClass().getSimpleName());
            return SpendTotals.zero();
        }
    }

    public SpendTotals runSpend(long runId, boolean excludeByok) {
        if (jdbc == null) {
            return SpendTotals.zero();
        }
        try {
            return jdbc.queryForObject("""
                    SELECT COALESCE(SUM(COALESCE(total_tokens, 0)), 0) AS tokens,
                           COALESCE(SUM(COALESCE(cost_usd, 0)), 0) AS cost_usd
                    FROM ai_usage_events
                    WHERE run_id = ?
                      AND status = 'SUCCESS'
                      AND (? = FALSE OR byok = FALSE)
                    """, (rs, i) -> new SpendTotals(
                    rs.getLong("tokens"),
                    nonNullCost(rs.getBigDecimal("cost_usd"))),
                    runId,
                    excludeByok);
        } catch (RuntimeException exception) {
            log.warn("AI budget unavailable scope=run runId={} fallback=zero cause={}", runId, exception.getClass().getSimpleName());
            return SpendTotals.zero();
        }
    }

    public AiUsageSummaryVO summarizeUser(long userId, int requestedDays) {
        int days = Math.max(1, Math.min(requestedDays, 90));
        var params = new MapSqlParameterSource("userId", userId).addValue("days", days);

        Map<String, Object> summary = namedJdbc.queryForMap("""
                SELECT COUNT(*) AS total_calls,
                       COUNT(*) FILTER (WHERE status = 'SUCCESS') AS success_calls,
                       COUNT(*) FILTER (WHERE status IN ('FAILED', 'CIRCUIT_OPEN')) AS failed_calls,
                       COUNT(*) FILTER (WHERE status = 'BUDGET_BLOCKED') AS budget_blocked_calls,
                       COUNT(*) FILTER (WHERE fallback_used = TRUE) AS fallback_calls,
                       COALESCE(SUM(COALESCE(prompt_tokens, 0)), 0) AS prompt_tokens,
                       COALESCE(SUM(COALESCE(completion_tokens, 0)), 0) AS completion_tokens,
                       COALESCE(SUM(COALESCE(total_tokens, 0)), 0) AS total_tokens,
                       COALESCE(SUM(COALESCE(cost_usd, 0)), 0) AS total_cost_usd,
                       COUNT(*) FILTER (WHERE usage_source = 'ACTUAL') AS actual_calls,
                       COUNT(*) FILTER (WHERE usage_source = 'ESTIMATED') AS estimated_calls,
                       COUNT(*) FILTER (WHERE usage_source = 'UNKNOWN') AS unknown_calls,
                       COALESCE(AVG(latency_ms), 0) AS avg_latency_ms,
                       AVG(first_token_ms) FILTER (WHERE first_token_ms IS NOT NULL) AS avg_first_token_ms
                FROM ai_usage_events
                WHERE user_id = :userId
                  AND created_at >= CURRENT_TIMESTAMP - make_interval(days => :days)
                """, params);

        List<BreakdownRowVO> byPhase = queryBreakdown("phase", params);
        List<BreakdownRowVO> byModel = queryBreakdown("model", params);
        List<BreakdownRowVO> byTaskKind = queryBreakdown("task_kind", params);

        Object rawFirstToken = summary.get("avg_first_token_ms");
        Double avgFirstToken = rawFirstToken == null ? null : round2(((Number) rawFirstToken).doubleValue());

        return new AiUsageSummaryVO(
                days,
                ((Number) summary.get("total_calls")).longValue(),
                ((Number) summary.get("success_calls")).longValue(),
                ((Number) summary.get("failed_calls")).longValue(),
                ((Number) summary.get("budget_blocked_calls")).longValue(),
                ((Number) summary.get("fallback_calls")).longValue(),
                ((Number) summary.get("prompt_tokens")).longValue(),
                ((Number) summary.get("completion_tokens")).longValue(),
                ((Number) summary.get("total_tokens")).longValue(),
                scaleCost(asBigDecimal(summary.get("total_cost_usd"))),
                ((Number) summary.get("actual_calls")).longValue(),
                ((Number) summary.get("estimated_calls")).longValue(),
                ((Number) summary.get("unknown_calls")).longValue(),
                round2(((Number) summary.get("avg_latency_ms")).doubleValue()),
                avgFirstToken,
                byPhase,
                byModel,
                byTaskKind);
    }

    public AiRunUsageVO findRunUsage(long userId, long runId) {
        Integer runExists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM agent_runs WHERE id = ? AND user_id = ?",
                Integer.class, runId, userId);
        List<AiUsageEventVO> events = jdbc.query("""
                SELECT id, run_id, task_kind, phase, call_type, provider, model, byok, fallback_used,
                       status, usage_source, prompt_tokens, completion_tokens, total_tokens,
                       cost_usd, latency_ms, first_token_ms, error_code, created_at
                FROM ai_usage_events
                WHERE user_id = ? AND run_id = ?
                ORDER BY created_at ASC, id ASC
                """, (rs, i) -> new AiUsageEventVO(
                rs.getLong("id"),
                rs.getObject("run_id") == null ? null : rs.getLong("run_id"),
                rs.getString("task_kind"),
                rs.getString("phase"),
                rs.getString("call_type"),
                rs.getString("provider"),
                rs.getString("model"),
                rs.getBoolean("byok"),
                rs.getBoolean("fallback_used"),
                rs.getString("status"),
                rs.getString("usage_source"),
                rs.getObject("prompt_tokens", Integer.class),
                rs.getObject("completion_tokens", Integer.class),
                rs.getObject("total_tokens", Integer.class),
                rs.getBigDecimal("cost_usd"),
                rs.getInt("latency_ms"),
                rs.getObject("first_token_ms", Integer.class),
                rs.getString("error_code"),
                rs.getObject("created_at", OffsetDateTime.class)),
                userId, runId);

        if ((runExists == null || runExists == 0) && events.isEmpty()) {
            throw new BusinessException(404, "Agent run not found");
        }

        long fg = 0L;
        long bg = 0L;
        long prompt = 0L;
        long completion = 0L;
        long total = 0L;
        BigDecimal cost = BigDecimal.ZERO;
        BigDecimal foregroundCost = BigDecimal.ZERO;
        BigDecimal backgroundCost = BigDecimal.ZERO;
        for (AiUsageEventVO event : events) {
            AiPhase parsed = parsePhase(event.phase());
            if (parsed.isBackground()) {
                bg++;
                backgroundCost = addCost(backgroundCost, event.costUsd());
            } else {
                fg++;
                foregroundCost = addCost(foregroundCost, event.costUsd());
            }
            if (event.promptTokens() != null) {
                prompt += event.promptTokens();
            }
            if (event.completionTokens() != null) {
                completion += event.completionTokens();
            }
            if (event.totalTokens() != null) {
                total += event.totalTokens();
            }
            if (event.costUsd() != null) {
                cost = cost.add(event.costUsd());
            }
        }
        return new AiRunUsageVO(runId, events.size(), fg, bg, prompt, completion, total, scaleCost(cost),
                foregroundCost, backgroundCost, events);
    }

    private static BigDecimal addCost(BigDecimal sum, BigDecimal next) {
        return sum == null || next == null ? null : sum.add(next);
    }

    public Optional<RunQuickSummary> summarizeRunQuick(long userId, long runId) {
        if (jdbc == null) {
            return Optional.empty();
        }
        try {
            record Row(String phase, String model, Integer prompt, Integer completion, Integer total,
                       BigDecimal cost, boolean fallback) {}
            List<Row> rows = jdbc.query("""
                    SELECT phase, model, prompt_tokens, completion_tokens, total_tokens, cost_usd, fallback_used
                    FROM ai_usage_events
                    WHERE user_id = ? AND run_id = ? AND status = 'SUCCESS'
                    ORDER BY id ASC
                    """, (rs, i) -> new Row(
                    rs.getString("phase"),
                    rs.getString("model"),
                    rs.getObject("prompt_tokens", Integer.class),
                    rs.getObject("completion_tokens", Integer.class),
                    rs.getObject("total_tokens", Integer.class),
                    rs.getBigDecimal("cost_usd"),
                    rs.getBoolean("fallback_used")),
                    userId, runId);
            if (rows.isEmpty()) {
                return Optional.empty();
            }
            int prompt = 0;
            int completion = 0;
            int total = 0;
            BigDecimal cost = BigDecimal.ZERO;
            boolean completeCost = true;
            boolean completePrompt = true;
            boolean completeCompletion = true;
            boolean completeTotal = true;
            boolean foreground = false;
            boolean fallback = false;
            String lastModel = null;
            String answerModel = null;
            for (Row row : rows) {
                if (parsePhase(row.phase()).isBackground()) continue;
                foreground = true;
                completePrompt &= row.prompt() != null;
                completeCompletion &= row.completion() != null;
                completeTotal &= row.total() != null;
                completeCost &= row.cost() != null;
                if (row.prompt() != null) prompt += row.prompt();
                if (row.completion() != null) completion += row.completion();
                if (row.total() != null) total += row.total();
                if (row.cost() != null) {
                    cost = cost.add(row.cost());
                }
                fallback |= row.fallback();
                if (row.model() != null && !row.model().isBlank()) {
                    lastModel = row.model();
                    if ("ANSWER".equals(row.phase())) {
                        answerModel = row.model();
                    }
                }
            }
            if (!foreground) return Optional.empty();
            return Optional.of(new RunQuickSummary(
                    answerModel != null ? answerModel : lastModel,
                    completePrompt ? prompt : null,
                    completeCompletion ? completion : null,
                    completeTotal ? total : null,
                    completeCost ? scaleCost(cost) : null,
                    fallback));
        } catch (RuntimeException exception) {
            log.debug("Unable to summarize quick usage for run {}: {}", runId, exception.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private List<BreakdownRowVO> queryBreakdown(String column, MapSqlParameterSource params) {
        String sql = """
                SELECT %s AS grp_key,
                       COUNT(*) AS calls,
                       COALESCE(SUM(COALESCE(total_tokens, 0)), 0) AS total_tokens,
                       COALESCE(SUM(COALESCE(cost_usd, 0)), 0) AS total_cost_usd,
                       COALESCE(AVG(latency_ms), 0) AS avg_latency_ms
                FROM ai_usage_events
                WHERE user_id = :userId
                  AND created_at >= CURRENT_TIMESTAMP - make_interval(days => :days)
                GROUP BY %s
                ORDER BY total_tokens DESC, calls DESC, grp_key ASC
                """.formatted(column, column);
        return namedJdbc.query(sql, params, (rs, i) -> new BreakdownRowVO(
                rs.getString("grp_key"),
                rs.getLong("calls"),
                rs.getLong("total_tokens"),
                scaleCost(nonNullCost(rs.getBigDecimal("total_cost_usd"))),
                round2(rs.getDouble("avg_latency_ms"))));
    }

    private void emitMetrics(
            String taskKind,
            AiPhase phase,
            CallType callType,
            String provider,
            String model,
            CallStatus status,
            boolean fallbackUsed,
            TokenUsage usage,
            BigDecimal costUsd) {
        if (meterRegistry == null) {
            return;
        }
        try {
            meterRegistry.counter("readin.ai.gateway.calls",
                    "provider", provider,
                    "model", model,
                    "phase", phase.name(),
                    "task", taskKind,
                    "call_type", callType.name(),
                    "status", status.name(),
                    "fallback", String.valueOf(fallbackUsed)).increment();

            if (usage.source() != UsageSource.UNKNOWN) {
                if (usage.promptTokens() != null && usage.promptTokens() > 0) {
                    meterRegistry.counter("readin.ai.gateway.tokens",
                            "provider", provider,
                            "model", model,
                            "phase", phase.name(),
                            "direction", "prompt",
                            "usage_source", usage.source().name()).increment(usage.promptTokens());
                }
                if (usage.completionTokens() != null && usage.completionTokens() > 0) {
                    meterRegistry.counter("readin.ai.gateway.tokens",
                            "provider", provider,
                            "model", model,
                            "phase", phase.name(),
                            "direction", "completion",
                            "usage_source", usage.source().name()).increment(usage.completionTokens());
                }
            }
            if (costUsd != null && costUsd.signum() > 0) {
                double microUsd = costUsd.multiply(ONE_MILLION).doubleValue();
                meterRegistry.counter("readin.ai.gateway.cost.micro_usd",
                        "provider", provider,
                        "model", model,
                        "phase", phase.name()).increment(microUsd);
            }
        } catch (RuntimeException ignored) {
            // Metrics must never disrupt model execution.
        }
    }

    private static AiPhase parsePhase(String raw) {
        if (raw == null) {
            return AiPhase.OTHER;
        }
        try {
            return AiPhase.valueOf(raw);
        } catch (IllegalArgumentException ignored) {
            return AiPhase.OTHER;
        }
    }

    private static BigDecimal asBigDecimal(Object value) {
        if (value == null) {
            return BigDecimal.ZERO;
        }
        if (value instanceof BigDecimal bd) {
            return bd;
        }
        return new BigDecimal(value.toString());
    }

    private static BigDecimal nonNullCost(BigDecimal value) {
        return value == null ? BigDecimal.ZERO : value;
    }

    private static BigDecimal scaleCost(BigDecimal value) {
        return nonNullCost(value).setScale(8, RoundingMode.HALF_UP);
    }

    private static double round2(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String truncate(String value, int maxLength, String fallback) {
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String trimmed = value.strip();
        return trimmed.length() <= maxLength ? trimmed : trimmed.substring(0, maxLength);
    }
}
