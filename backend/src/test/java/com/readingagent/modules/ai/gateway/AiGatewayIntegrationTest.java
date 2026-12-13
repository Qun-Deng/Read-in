package com.readingagent.modules.ai.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.agent.graph.AgentTraceRecorder;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallStatus;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallType;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.TokenUsage;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import io.jsonwebtoken.Jwts;
import java.math.BigDecimal;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class AiGatewayIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
        registry.add("ai.gateway.budget.enabled", () -> "true");
        registry.add("ai.gateway.budget.daily-token-limit", () -> "10000");
        registry.add("ai.gateway.budget.daily-cost-usd-limit", () -> "1.00");
        registry.add("ai.gateway.budget.per-run-token-limit", () -> "5000");
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired AiUsageLedger ledger;
    @Autowired AiBudgetGuard budgetGuard;
    @Autowired AgentTraceRecorder traceRecorder;

    @Test
    void requiresAuthenticationForGatewayEndpoints() throws Exception {
        mvc.perform(get("/api/ai/usage/summary")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ai/usage/runs/1")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ai/budget")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/ai/gateway/status")).andExpect(status().isUnauthorized());
    }

    @Test
    void persistsRunAttributedForegroundAndAsyncUsageWithStrictUserIsolationAndBudgeting() throws Exception {
        AuthenticatedUser reader = registerAndLogin("gw_a_" + shortId());
        AuthenticatedUser other = registerAndLogin("gw_b_" + shortId());

        UUID requestId = UUID.randomUUID();
        Long runId = traceRecorder.startRun(reader.id(), null, requestId, "READING_AGENT", "LIBRARY");
        assertThat(runId).isNotNull();

        // Foreground ASSESS + ANSWER + EMBEDDING, plus async TITLE & MEMORY correlated to the same runId.
        ledger.record(new UsageEvent(reader.id(), runId, null, requestId, "CROSS_BOOK_COMPARE",
                AiPhase.ASSESS, CallType.CHAT, "system", "gpt-4o-mini", false, false, CallStatus.SUCCESS,
                new TokenUsage(800, 120, 920, UsageSource.ACTUAL), new BigDecimal("0.00019200"),
                320L, null, null));
        ledger.record(new UsageEvent(reader.id(), runId, null, requestId, "CROSS_BOOK_COMPARE",
                AiPhase.ANSWER, CallType.CHAT_STREAM, "system", "gpt-4o-mini", false, true, CallStatus.SUCCESS,
                new TokenUsage(1200, 400, 1600, UsageSource.ACTUAL), new BigDecimal("0.00042000"),
                950L, 180L, null));
        ledger.record(new UsageEvent(reader.id(), runId, null, requestId, "CROSS_BOOK_COMPARE",
                AiPhase.TITLE, CallType.CHAT, "system", "gpt-4o-mini", false, false, CallStatus.SUCCESS,
                new TokenUsage(200, 20, 220, UsageSource.ESTIMATED), new BigDecimal("0.00004200"),
                210L, null, null));
        ledger.record(new UsageEvent(reader.id(), runId, null, requestId, "CROSS_BOOK_COMPARE",
                AiPhase.MEMORY, CallType.CHAT, "system", "gpt-4o-mini", false, false, CallStatus.SUCCESS,
                new TokenUsage(300, 60, 360, UsageSource.ACTUAL), new BigDecimal("0.00008100"),
                260L, null, null));

        // Separate user's event must never appear in reader's summary or budget.
        ledger.record(new UsageEvent(other.id(), null, null, null, "LEGACY",
                AiPhase.ANSWER, CallType.CHAT_STREAM, "system", "gpt-4o", false, false, CallStatus.SUCCESS,
                new TokenUsage(5000, 1000, 6000, UsageSource.ACTUAL), new BigDecimal("0.02250000"),
                1100L, 250L, null));

        // 1. Usage summary for reader
        mvc.perform(get("/api/ai/usage/summary").param("days", "7")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalCalls").value(4))
                .andExpect(jsonPath("$.data.successCalls").value(4))
                .andExpect(jsonPath("$.data.fallbackCalls").value(1))
                .andExpect(jsonPath("$.data.totalTokens").value(3100))
                .andExpect(jsonPath("$.data.actualUsageCalls").value(3))
                .andExpect(jsonPath("$.data.estimatedUsageCalls").value(1))
                .andExpect(jsonPath("$.data.avgFirstTokenMs").value(180.0))
                .andExpect(jsonPath("$.data.byPhase.length()").value(4))
                .andExpect(jsonPath("$.data.byTaskKind[0].key").value("CROSS_BOOK_COMPARE"));

        // 2. Per-run usage includes foreground (2) + background (2) = 4 calls
        var snapshot = ledger.summarizeRunQuick(reader.id(), runId).orElseThrow();
        assertThat(snapshot.totalTokens()).isEqualTo(2520);
        assertThat(snapshot.totalCostUsd()).isEqualByComparingTo("0.000612");
        assertThat(ledger.summarizeRunQuick(other.id(), runId)).isEmpty();
        mvc.perform(get("/api/ai/usage/runs/{runId}", runId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.runId").value(runId))
                .andExpect(jsonPath("$.data.totalCalls").value(4))
                .andExpect(jsonPath("$.data.foregroundCalls").value(2))
                .andExpect(jsonPath("$.data.backgroundCalls").value(2))
                .andExpect(jsonPath("$.data.foregroundCostUsd").value(0.000612))
                .andExpect(jsonPath("$.data.backgroundCostUsd").value(0.000123))
                .andExpect(jsonPath("$.data.totalTokens").value(3100))
                .andExpect(jsonPath("$.data.events.length()").value(4));

        // Other user cannot inspect reader's run usage
        mvc.perform(get("/api/ai/usage/runs/{runId}", runId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());

        // 3. Budget status reflects live DB spend
        mvc.perform(get("/api/ai/budget")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.dailyTokensUsed").value(3100))
                .andExpect(jsonPath("$.data.dailyTokenLimit").value(10000))
                .andExpect(jsonPath("$.data.softDegraded").value(false));

        // Pushing run usage past 5000 triggers RUN_TOKEN_LIMIT
        ledger.record(new UsageEvent(reader.id(), runId, null, requestId, "CROSS_BOOK_COMPARE",
                AiPhase.DECISION, CallType.CHAT, "system", "gpt-4o-mini", false, false, CallStatus.SUCCESS,
                new TokenUsage(2000, 100, 2100, UsageSource.ACTUAL), new BigDecimal("0.00036000"),
                150L, null, null));
        var overRun = budgetGuard.evaluate(reader.id(), runId, AiPhase.ANSWER, false);
        assertThat(overRun.allowed()).isFalse();
        assertThat(overRun.reasonCode()).isEqualTo("RUN_TOKEN_LIMIT");

        // 4. Gateway status endpoint
        mvc.perform(get("/api/ai/gateway/status")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.budgetEnabled").value(true))
                .andExpect(jsonPath("$.data.streamUsageEnabled").value(true))
                .andExpect(jsonPath("$.data.userUsingByok").value(false))
                .andExpect(jsonPath("$.data.providers[0]").value("system"));
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk());
        String body = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode data = json.readTree(body).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private static String bearer(AuthenticatedUser user) {
        return "Bearer " + user.token();
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private record AuthenticatedUser(long id, String token) {}
}
