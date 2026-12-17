package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.ai.gateway.AiUsageLedger.SpendTotals;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** Admission and settlement commit independently of the enclosing business transaction. */
@Service
public class BudgetReservations {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final AiGatewayProperties.Budget limits;
    private final AiUsageLedger ledger;
    private final AiPricingCatalog prices;

    public BudgetReservations(JdbcTemplate db, PlatformTransactionManager manager,
                              AiGatewayProperties properties, AiUsageLedger ledger, AiPricingCatalog prices) {
        this.db = db;
        this.ledger = ledger;
        this.prices = prices;
        this.limits = properties.getBudget();
        this.tx = new TransactionTemplate(manager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        tx.setTimeout(5);
    }

    public boolean applies(boolean byok) {
        return limits.isEnabled() && !(byok && limits.isByokExempt());
    }

    public static int promptBound(Prompt prompt) {
        long bytes = 128;
        for (var message : prompt.getInstructions()) {
            bytes += 32L + size(message.getText());
            if (message instanceof org.springframework.ai.chat.messages.AssistantMessage assistant) {
                for (var call : assistant.getToolCalls()) bytes += 64L + size(call.arguments()) + size(call.name());
            }
            if (message instanceof org.springframework.ai.chat.messages.ToolResponseMessage tools) {
                for (var result : tools.getResponses()) bytes += 64L + size(result.responseData());
            }
        }
        if (prompt.getOptions() instanceof ToolCallingChatOptions tools && tools.getToolCallbacks()!=null) {
            for (var tool : tools.getToolCallbacks()) {
                var def = tool.getToolDefinition();
                bytes += 64L + size(def.name()) + size(def.description()) + size(def.inputSchema());
            }
        }
        return Math.toIntExact(bytes);
    }

    public static int embeddingBound(List<String> texts) {
        return Math.toIntExact(texts.stream().mapToLong(s -> size(s)+4L).sum());
    }

    private static int size(String text) {
        return text == null ? 0 : text.getBytes(StandardCharsets.UTF_8).length;
    }

    public UUID reserve(Long user, AiCallContext.Snapshot ctx, String model, boolean byok, int input, int output) {
        if (!applies(byok)) return null;
        if (input<0 || output<0) throw new IllegalArgumentException("Invalid token bound");
        boolean platform = !byok && (limits.getPlatformDailyTokenLimit()>0 || positive(limits.getPlatformDailyCostUsdLimit()));
        boolean money = (!byok && positive(limits.getPlatformDailyCostUsdLimit()))
                || positive(limits.getDailyCostUsdLimit()) || positive(limits.getMonthlyCostUsdLimit())
                || positive(limits.getPerRunCostUsdLimit());
        BigDecimal cost = prices.calculateCostUsd(model, new TokenUsage(input,output,null,UsageSource.ESTIMATED));
        if (cost==null && money) throw new BusinessException(429,"模型价格未知，无法预留费用");
        BigDecimal usd = cost==null ? BigDecimal.ZERO : cost;
        long tokens = (long)input+output;
        return tx.execute(status -> {
            // Lock order is global -> user. A waiting transaction takes a fresh snapshot after the lock.
            if (platform) lock("platform");
            OffsetDateTime now = db.queryForObject("""
                    SELECT clock_timestamp() FROM pg_advisory_xact_lock(hashtextextended(?,13001))
                    """,OffsetDateTime.class,"reader:"+user);
            var day = now.withOffsetSameInstant(java.time.ZoneOffset.UTC).toLocalDate().atStartOfDay().atOffset(java.time.ZoneOffset.UTC);
            if (platform) check(spend("NOT byok AND created_at>=?", day),tokens,usd,
                    limits.getPlatformDailyTokenLimit(),limits.getPlatformDailyCostUsdLimit(),"平台今日");
            var totals=readerTotals(user,ctx.runId(),day);
            if (ctx.runId()!=null) check(totals.run(),
                    tokens,usd,limits.getPerRunTokenLimit(),limits.getPerRunCostUsdLimit(),"本轮");
            var daily = totals.day();
            check(daily,tokens,usd,limits.getDailyTokenLimit(),limits.getDailyCostUsdLimit(),"今日");
            if (limits.isSoftDegradeBackground() && ctx.phase().isBackground()
                    && AiBudgetGuard.isAboveSoftThreshold(daily,limits)) {
                throw new BusinessException(429,"接近每日预算上限，暂停后台任务");
            }
            if (positive(limits.getMonthlyCostUsdLimit())) check(totals.month(),tokens,usd,0,limits.getMonthlyCostUsdLimit(),"本月");
            UUID id = UUID.randomUUID();
            db.update("""
                    INSERT INTO ai_budget_reservations(call_id,user_id,run_id,request_id,model,byok,phase,
                        state,reserved_tokens,reserved_usd,created_at,expires_at)
                    VALUES (?,?,?,?,?,?,?,'RESERVED',?,?,?,clock_timestamp()+interval '30 seconds')
                    """,id,user,ctx.runId(),ctx.requestId(),model,byok,ctx.phase().name(),tokens,usd,now);
            return id;
        });
    }

    private record Totals(SpendTotals run,SpendTotals day,SpendTotals month) {}

    // This query must follow (not share a statement snapshot with) lock acquisition.
    // Runs can cross UTC midnight or month end; include the whole run in that case.
    private Totals readerTotals(Long user,Long run,OffsetDateTime day) {
        String owner=user==null ? "user_id IS NULL" : "user_id=?";
        var month=day.withDayOfMonth(1);
        var from=positive(limits.getMonthlyCostUsdLimit()) ? month : day;
        var args=new java.util.ArrayList<Object>();
        java.util.Collections.addAll(args,run,run,day,day,month);
        if (user!=null) args.add(user);
        java.util.Collections.addAll(args,!limits.isByokExempt(),from,run);
        return db.queryForObject("""
                SELECT coalesce(sum(tokens) FILTER (WHERE run_id=?),0),
                       coalesce(sum(usd) FILTER (WHERE run_id=?),0),
                       coalesce(sum(tokens) FILTER (WHERE created_at>=?),0),
                       coalesce(sum(usd) FILTER (WHERE created_at>=?),0),
                       coalesce(sum(usd) FILTER (WHERE created_at>=?),0)
                FROM ai_budget_spend
                WHERE %s AND (NOT byok OR ?) AND (created_at>=? OR run_id=?)
                """.formatted(owner),(rs,i)->new Totals(new SpendTotals(rs.getLong(1),rs.getBigDecimal(2)),
                        new SpendTotals(rs.getLong(3),rs.getBigDecimal(4)),new SpendTotals(0,rs.getBigDecimal(5))),
                args.toArray());
    }

    private void lock(String key) {
        db.queryForObject("SELECT pg_advisory_xact_lock(hashtextextended(?, 13001))",Object.class,key);
    }

    private static boolean positive(BigDecimal limit) { return limit!=null && limit.signum()>0; }

    private void check(SpendTotals used,long tokens,BigDecimal usd,long tokenLimit,BigDecimal costLimit,String scope) {
        if (tokenLimit>0 && tokens>tokenLimit-used.totalTokens()
                || positive(costLimit) && used.totalCostUsd().add(usd).compareTo(costLimit)>0) {
            throw new BusinessException(429,scope+" AI 额度不足，请缩小问题范围或稍后再试");
        }
    }

    private SpendTotals spend(String filter,Object... args) {
        return db.queryForObject("SELECT coalesce(sum(tokens),0),coalesce(sum(usd),0) FROM ai_budget_spend WHERE "+filter,
                (rs,i)->new SpendTotals(rs.getLong(1),rs.getBigDecimal(2)),args);
    }

    public SpendTotals used(long user, java.time.Instant since) {
        return spend("user_id=? AND (NOT byok OR ?) AND created_at>=?",user,!limits.isByokExempt(),
                since.atOffset(java.time.ZoneOffset.UTC));
    }

    /** Mark sent inside the breaker supplier. Failure before dispatch is the only automatic release. */
    public void dispatch(UUID id) {
        if (id==null) return;
        int updated = tx.execute(s->db.update("""
                UPDATE ai_budget_reservations SET state='IN_FLIGHT',expires_at=clock_timestamp()+interval '10 minutes'
                WHERE call_id=? AND state='RESERVED' AND expires_at>clock_timestamp()
                """,id));
        if (updated!=1) throw new BusinessException(409,"额度预留已失效");
    }

    public void recordSafely(UUID id, UsageEvent event) {
        try {
            settle(id,event);
        } catch (RuntimeException failure) {
            // Never replay a completed provider operation on ledger failure. Keep the hold.
            org.slf4j.LoggerFactory.getLogger(BudgetReservations.class).error(
                    "AI settlement requires reconciliation callId={} cause={}",id,failure.getClass().getSimpleName());
        }
    }

    public void settle(UUID id, UsageEvent event) {
        tx.executeWithoutResult(s->{
            TokenUsage usage=event.usage();
            boolean actual=event.status()==AiUsageLedger.CallStatus.SUCCESS && usage!=null
                    && usage.source()==UsageSource.ACTUAL && usage.totalTokens()!=null
                    && usage.promptTokens()!=null && usage.completionTokens()!=null && event.costUsd()!=null
                    && usage.totalTokens()==(long)usage.promptTokens()+usage.completionTokens();
            int updated=db.update("""
                    UPDATE ai_budget_reservations
                    SET state=CASE WHEN state='RESERVED' THEN 'RELEASED' WHEN ? THEN 'SETTLED' ELSE 'REVIEW' END,
                        charged_tokens=CASE WHEN ? THEN CAST(? AS bigint) END, charged_usd=CASE WHEN ? THEN CAST(? AS numeric) END,
                        settled_at=clock_timestamp()
                    WHERE call_id=? AND user_id IS NOT DISTINCT FROM ? AND state IN ('RESERVED','IN_FLIGHT','REVIEW')
                        AND settled_at IS NULL
                    """,actual,actual,actual?usage.totalTokens():null,actual,event.costUsd(),id,event.userId());
            if (updated==1) ledger.persist(event,id);
        });
    }

    @Scheduled(fixedDelayString="${ai.gateway.budget.sweep-ms:60000}",initialDelayString="${ai.gateway.budget.sweep-ms:60000}")
    public void expire() {
        db.update("""
                WITH stale AS (SELECT call_id FROM ai_budget_reservations
                  WHERE state IN ('RESERVED','IN_FLIGHT') AND expires_at<=clock_timestamp()
                  ORDER BY expires_at LIMIT 200 FOR UPDATE SKIP LOCKED)
                UPDATE ai_budget_reservations b SET state=CASE WHEN state='RESERVED' THEN 'RELEASED' ELSE 'REVIEW' END
                FROM stale WHERE b.call_id=stale.call_id
                """);
    }

    /** Operator-only reconciliation; the reference is a receipt, never a reader-supplied estimate. */
    public boolean reconcile(UUID id,long tokens,BigDecimal usd,String receipt) {
        if (tokens<0 || usd==null || usd.signum()<0 || receipt==null || receipt.isBlank() || receipt.length()>160)
            throw new IllegalArgumentException("Invalid receipt");
        return db.update("""
                UPDATE ai_budget_reservations SET state='SETTLED',charged_tokens=?,charged_usd=?,
                    settled_at=clock_timestamp(),reconciliation_ref=? WHERE call_id=? AND state='REVIEW'
                """,tokens,usd,receipt,id)==1;
    }
}
