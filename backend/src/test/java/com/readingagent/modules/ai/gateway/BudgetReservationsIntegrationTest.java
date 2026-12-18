package com.readingagent.modules.ai.gateway;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallStatus;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallType;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.*;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@Testcontainers
class BudgetReservationsIntegrationTest {
    @Container static final PostgreSQLContainer<?> PG = new PostgreSQLContainer<>("pgvector/pgvector:pg17");
    private final AiGatewayProperties props = new AiGatewayProperties();
    private final AiPricingCatalog prices = new AiPricingCatalog(props);
    private final AiCallContext.Snapshot ctx = AiCallContext.Snapshot.empty().withPhase(AiPhase.ANSWER);
    private JdbcTemplate db;
    private long user;
    private BudgetReservations a,b;

    private static DriverManagerDataSource source() {
        return new DriverManagerDataSource(PG.getJdbcUrl(), PG.getUsername(), PG.getPassword());
    }

    @BeforeAll static void migrate() {
        Flyway.configure().dataSource(source()).load().migrate();
    }

    private BudgetReservations node() {
        var ds = source();
        var jdbc = new JdbcTemplate(ds);
        return new BudgetReservations(jdbc,new DataSourceTransactionManager(ds),props,
                new AiUsageLedger(jdbc,Optional.empty()),prices);
    }

    @BeforeEach void init() {
        db = new JdbcTemplate(source());
        db.update("DELETE FROM ai_usage_events");
        db.update("DELETE FROM ai_budget_reservations");
        user = db.queryForObject("INSERT INTO users(username,password_hash) VALUES (?, 'test') RETURNING id",
                Long.class,UUID.randomUUID().toString());
        props.getBudget().setEnabled(true);
        props.getBudget().setDailyTokenLimit(1000);
        a=node();
        b=node();
    }

    @Test void twoNodesAdmitExactlyFiveAndSettleOnce() throws Exception {
        var gate = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(12)) {
            var futures = java.util.stream.IntStream.range(0,24).mapToObj(i -> pool.submit(()->{
                gate.await();
                try { return (i%2==0?a:b).reserve(user,ctx,"deepseek-flash",false,120,80); }
                catch (BusinessException denied) { assertThat(denied.getCode()).isEqualTo(429); return null; }
            })).toList();
            gate.countDown();
            var ids = new java.util.ArrayList<UUID>();
            for (var future:futures) {
                var id=future.get(20,TimeUnit.SECONDS);
                if (id!=null) ids.add(id);
            }
            assertThat(ids).hasSize(5);
            var id=ids.getFirst();
            a.dispatch(id);
            assertThatThrownBy(()->b.dispatch(id)).isInstanceOf(BusinessException.class);
            var event = new UsageEvent(user,null,null,null,"QA",AiPhase.ANSWER,CallType.CHAT,"system",
                    "deepseek-flash",false,false,CallStatus.SUCCESS,new TokenUsage(40,10,50,UsageSource.ACTUAL),
                    new BigDecimal("0.000024"),1L,null,null);
            var one=pool.submit(()->a.settle(id,event));
            var two=pool.submit(()->b.settle(id,event));
            one.get();
            two.get();
            assertThat(db.queryForObject("SELECT count(*) FROM ai_usage_events WHERE call_id=?",Integer.class,id)).isOne();
            assertThat(a.used(user,Instant.EPOCH).totalTokens()).isEqualTo(850);
        }
    }

    @Test void expireOnlyUndispatchedAndRequireReceiptForUnknown() {
        UUID sent=a.reserve(user,ctx,"deepseek-flash",false,300,200);
        a.dispatch(sent);
        UUID pending=b.reserve(user,ctx,"deepseek-flash",false,300,200);
        db.update("UPDATE ai_budget_reservations SET expires_at=now()-interval '1 minute'");
        b.expire();
        a.expire();
        assertThatThrownBy(()->a.dispatch(pending)).isInstanceOf(BusinessException.class);
        assertThat(b.used(user,Instant.EPOCH).totalTokens()).isEqualTo(500);
        assertThat(a.reconcile(sent,42,BigDecimal.ONE,"receipt-42")).isTrue();
        assertThat(b.reconcile(sent,0,BigDecimal.ZERO,"wrong")).isFalse();
        assertThat(b.used(user,Instant.EPOCH).totalTokens()).isEqualTo(42);
    }

    @Test void mismatchedReceiptsKeepTheHoldAndReconciliationNeverRepricesTheReservation() {
        var id = a.reserve(user,ctx,"deepseek-flash",false,120,80);
        a.dispatch(id);
        var wrongRate = new UsageEvent(user,null,null,null,"QA",AiPhase.ANSWER,CallType.CHAT,"system",
                "deepseek-flash",false,false,CallStatus.SUCCESS,new TokenUsage(40,10,50,UsageSource.ACTUAL),
                BigDecimal.ZERO,1L,null,null);
        a.settle(id,wrongRate);
        assertThat(b.used(user,Instant.EPOCH).totalTokens()).isEqualTo(200);
        assertThat(b.used(user,Instant.EPOCH).totalCostUsd()).isEqualByComparingTo("0.00013200");
        assertThat(b.reconcile(id,50,new BigDecimal("0.00000840"),"verified")).isTrue();
        assertThat(a.used(user,Instant.EPOCH).totalTokens()).isEqualTo(50);
        assertThat(db.queryForObject("SELECT reserved_usd FROM ai_budget_reservations WHERE call_id=?",
                BigDecimal.class,id)).isEqualByComparingTo("0.00013200");
        assertThat(db.queryForObject("SELECT reserved_tokens FROM ai_budget_reservations WHERE call_id=?",
                Long.class,id)).isEqualTo(200);
    }

    @Test void monthAndRunStillIncludeEarlierDatesAfterCombinedAggregation() {
        var limit=props.getBudget();
        limit.setDailyTokenLimit(5000);
        limit.setPerRunTokenLimit(100);
        var run=ctx.withRun(7L,2L,UUID.randomUUID());
        var id=a.reserve(user,run,"deepseek-flash",false,60,40);
        db.update("UPDATE ai_budget_reservations SET created_at=now()-interval '35 days' WHERE call_id=?",id);
        assertThatThrownBy(()->b.reserve(user,run,"deepseek-flash",false,1,0))
                .isInstanceOf(BusinessException.class).hasMessageContaining("本轮");
        limit.setMonthlyCostUsdLimit(new BigDecimal("0.00003000"));
        a.reserve(user,ctx,"deepseek-flash",false,100,0);
        assertThatThrownBy(()->b.reserve(user,ctx,"deepseek-flash",false,1,0))
                .isInstanceOf(BusinessException.class).hasMessageContaining("本月");
    }

    @Test void currencyBudgetCoversOtherReadersAndRejectsUnknownPrices() {
        props.getBudget().setPlatformDailyCostUsdLimit(new BigDecimal("0.00003000"));
        a.reserve(user,ctx,"deepseek-flash",false,100,0);
        assertThatThrownBy(()->b.reserve(null,ctx,"deepseek-flash",false,1,0)).isInstanceOf(BusinessException.class);
        assertThatThrownBy(()->b.reserve(user,ctx,"unknown",false,1,0)).isInstanceOf(BusinessException.class);
        assertThat(a.reserve(user,ctx,"unknown",true,5000,5000)).isNull();
    }

    @Test void matchedTokenizerReducesTheActualHoldWithoutWeakeningEitherCap() {
        var model = mock(ChatModel.class);
        var router = mock(UserAiModelRouter.class);
        when(router.resolveRoute(any(),any())).thenReturn(new AiRoutePlan(
                new AiRoutePlan.ModelEndpoint("system","gpt-4o",model,false,false), List.of()));
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("response lost"));
        var gateway = new AiGatewayService(router,null,null,prices,new AiUsageLedger(db,Optional.empty()),props);
        ReflectionTestUtils.setField(gateway,"reservations",a);
        var prompt = new Prompt("中文".repeat(100),
                org.springframework.ai.openai.OpenAiChatOptions.builder().maxTokens(10).build());
        props.getBudget().setDailyTokenLimit(270);
        props.getBudget().setDailyCostUsdLimit(new BigDecimal("0.00074999"));
        assertThatThrownBy(() -> UserContext.callAs(user, () -> gateway.call(prompt))).isInstanceOf(BusinessException.class);
        props.getBudget().setDailyCostUsdLimit(new BigDecimal("0.00075000"));
        props.getBudget().setDailyTokenLimit(269);
        assertThatThrownBy(() -> UserContext.callAs(user, () -> gateway.call(prompt))).isInstanceOf(BusinessException.class);
        verify(model, never()).call(any(Prompt.class));
        props.getBudget().setDailyTokenLimit(270);
        assertThatThrownBy(() -> UserContext.callAs(user, () -> gateway.call(prompt))).isInstanceOf(IllegalStateException.class);
        assertThat(b.used(user,Instant.EPOCH).totalTokens()).isEqualTo(270);
        assertThat(b.used(user,Instant.EPOCH).totalCostUsd()).isEqualByComparingTo("0.00075000");
        verify(model).call(any(Prompt.class));
    }

    @Test void fallbackMustObtainNewQuotaAndCannotReuseAnAmbiguousAttempt() {
        props.getBudget().setDailyTokenLimit(6000);
        var model=mock(ChatModel.class);
        var alternate=mock(ChatModel.class);
        var router=mock(UserAiModelRouter.class);
        when(router.resolveRoute(any(),any())).thenReturn(new AiRoutePlan(
                new AiRoutePlan.ModelEndpoint("system","deepseek-flash",model,false,false),List.of(
                new AiRoutePlan.ModelEndpoint("other","deepseek-chat",alternate,false,true))));
        when(model.call(any(Prompt.class))).thenThrow(new IllegalStateException("lost response"));
        var gateway=new AiGatewayService(router,null,null,prices,new AiUsageLedger(db,Optional.empty()),props);
        ReflectionTestUtils.setField(gateway,"reservations",a);
        assertThatThrownBy(()->UserContext.callAs(user,()->gateway.call(new Prompt("test"))))
                .isInstanceOfSatisfying(BusinessException.class,e->assertThat(e.getCode()).isEqualTo(429));
        verify(alternate,never()).call(any(Prompt.class));
        assertThat(db.queryForObject("SELECT state FROM ai_budget_reservations",String.class)).isEqualTo("REVIEW");
        assertThat(db.queryForList("SELECT status FROM ai_usage_events ORDER BY id",String.class))
                .containsExactly("FAILED","BUDGET_BLOCKED");
    }

    @Test void anUnsentCallReleasesAndLateDuplicateSettlementIsIgnored() {
        var id=a.reserve(user,ctx,"deepseek-flash",false,120,80);
        var event=new UsageEvent(user,null,null,null,"QA",AiPhase.ANSWER,CallType.CHAT,"system",
                "deepseek-flash",false,false,CallStatus.CIRCUIT_OPEN,TokenUsage.unknown(),null,0L,null,null);
        a.settle(id,event);
        b.settle(id,event);
        assertThat(a.used(user,Instant.EPOCH).totalTokens()).isZero();
        assertThat(db.queryForObject("SELECT count(*) FROM ai_usage_events",Integer.class)).isOne();
    }

    @Test void unsubscribedStreamHasNoHoldAndCancellationDoesNotReleaseUnknownSpend() {
        props.getBudget().setDailyTokenLimit(6000);
        var model=mock(ChatModel.class);
        var router=mock(UserAiModelRouter.class);
        when(router.resolveRoute(any(),any())).thenReturn(new AiRoutePlan(
                new AiRoutePlan.ModelEndpoint("system","deepseek-flash",model,false,false),List.of()));
        when(model.stream(any(Prompt.class))).thenReturn(Flux.never());
        var gateway=new AiGatewayService(router,null,null,prices,new AiUsageLedger(db,Optional.empty()),props);
        ReflectionTestUtils.setField(gateway,"reservations",a);
        var flux=UserContext.callAs(user,()->gateway.stream(new Prompt("test")));
        assertThat(a.used(user,Instant.EPOCH).totalTokens()).isZero();
        var subscription=flux.subscribe();
        subscription.dispose();
        org.awaitility.Awaitility.await().atMost(5,TimeUnit.SECONDS).untilAsserted(() ->
                assertThat(db.queryForObject("SELECT state FROM ai_budget_reservations",String.class)).isEqualTo("REVIEW"));
        assertThat(b.used(user,Instant.EPOCH).totalTokens()).isGreaterThan(4096);
        assertThatThrownBy(()->flux.blockLast(java.time.Duration.ofSeconds(4))).isInstanceOf(BusinessException.class);
        verify(model,times(1)).stream(any(Prompt.class));
    }
}
