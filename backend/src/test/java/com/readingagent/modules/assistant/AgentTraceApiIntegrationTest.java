package com.readingagent.modules.assistant;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AgentTraceApiIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;

    @Test
    void returnsTenantScopedRunsStepsAndAggregatedMetrics() throws Exception {
        AuthenticatedUser reader = registerAndLogin("trace_a_" + shortId());
        AuthenticatedUser stranger = registerAndLogin("trace_b_" + shortId());

        long run1 = jdbc.queryForObject("""
                INSERT INTO agent_runs (
                    user_id, request_id, agent_name, mode, status,
                    tool_calls, reflection_rounds, evidence_count, duration_ms, finished_at)
                VALUES (?, ?, 'ASSISTANT', 'IDEA_SYNTHESIS', 'COMPLETED', 3, 1, 4, 820, CURRENT_TIMESTAMP)
                RETURNING id
                """, Long.class, reader.id(), UUID.randomUUID());
        jdbc.update("""
                INSERT INTO agent_run_steps (run_id, user_id, step_index, node_name, summary, duration_ms)
                VALUES (?, ?, 0, 'plan_and_route', '模式跨书综合', 120),
                       (?, ?, 1, 'execute_tools', '并行执行 3 项工具', 260)
                """, run1, reader.id(), run1, reader.id());

        long run2 = jdbc.queryForObject("""
                INSERT INTO agent_runs (
                    user_id, request_id, agent_name, mode, status,
                    tool_calls, reflection_rounds, evidence_count, duration_ms, error_message, finished_at)
                VALUES (?, ?, 'ASSISTANT', 'FACT_QA', 'FAILED', 1, 0, 0, 400, 'TimeoutException', CURRENT_TIMESTAMP)
                RETURNING id
                """, Long.class, reader.id(), UUID.randomUUID());
        jdbc.update("""
                INSERT INTO agent_run_steps (run_id, user_id, step_index, node_name, summary, duration_ms)
                VALUES (?, ?, 0, 'plan_and_route', '超时中断', 390)
                """, run2, reader.id());

        // Stranger's run must stay isolated.
        jdbc.update("""
                INSERT INTO agent_runs (user_id, request_id, agent_name, mode, status, duration_ms)
                VALUES (?, ?, 'ASSISTANT', 'FACT_QA', 'COMPLETED', 100)
                """, stranger.id(), UUID.randomUUID());

        mvc.perform(get("/api/assistant/runs").param("limit", "10")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andExpect(jsonPath("$.data[?(@.id == " + run1 + ")].steps[0].nodeName").value("plan_and_route"));

        mvc.perform(get("/api/assistant/runs/{runId}", run1)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.mode").value("IDEA_SYNTHESIS"))
                .andExpect(jsonPath("$.data.steps", hasSize(2)));

        mvc.perform(get("/api/assistant/runs/{runId}", run1)
                        .header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isNotFound());

        mvc.perform(get("/api/assistant/metrics").param("days", "30")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalRuns").value(2))
                .andExpect(jsonPath("$.data.completedRuns").value(1))
                .andExpect(jsonPath("$.data.failedRuns").value(1))
                .andExpect(jsonPath("$.data.successRate").value(0.5))
                .andExpect(jsonPath("$.data.reflectionTriggerRate").value(0.5))
                .andExpect(jsonPath("$.data.nodeMetrics[0].nodeName").value("plan_and_route"));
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

    private record AuthenticatedUser(long id, String token) {
    }
}
