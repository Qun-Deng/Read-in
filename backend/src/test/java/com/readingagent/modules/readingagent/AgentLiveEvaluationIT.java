package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.util.JwtUtil;
import com.readingagent.modules.ai.gateway.AiGatewayService;
import com.readingagent.modules.ai.gateway.AiGatewayProperties;
import com.readingagent.modules.ai.gateway.AiUsageLedger;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingScope;
import com.readingagent.modules.readingagent.service.AgentConversationStore;
import io.jsonwebtoken.Jwts;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.web.reactive.function.client.WebClient;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

/** Explicit -Dtest only. Live use additionally requires an environment opt-in. */
@EnabledIfSystemProperty(named = "eval.agent.mode", matches = "offline|live")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "chat.stream.timeout-ms=90000", "spring.ai.retry.max-attempts=1",
        "readingagent.routes.direct-stats=false", "readingagent.mcp.enabled=false", "rag.rerank.base-url=",
        "spring.ai.mcp.client.enabled=false", "ai.rate-limit.enabled=false", "spring.ai.openai.chat.options.temperature=0"
})
@Testcontainers
class AgentLiveEvaluationIT {
    private static final boolean LIVE = "live".equals(System.getProperty("eval.agent.mode"));
    private static final String ARM = System.getProperty("eval.agent.arm", "B");
    private static final boolean GUIDED = !ARM.equals("A");
    private static final boolean BACKGROUND = Boolean.getBoolean("eval.agent.background");
    private static final String MAIN = LIVE ? System.getenv("CHAT_MODEL") : "gpt-4o-mini";
    private static final String LIGHT = LIVE ? System.getenv("EVAL_LIGHT_MODEL") : "gpt-4.1-nano";
    private static final int MAX_CALLS = Integer.getInteger("eval.agent.maxCalls", 160);
    private static final String BASE = System.getenv().getOrDefault("OPENAI_BASE_URL", "https://api.openai.com");

    @Container @ServiceConnection
    static final PostgreSQLContainer<?> DB = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry props) {
        if (!List.of("A", "B", "C").contains(ARM) || MAX_CALLS < 1) throw new IllegalArgumentException("Invalid arm or call limit");
        String key = LIVE ? System.getenv("OPENAI_API_KEY") : "offline";
        if (LIVE && (!"yes".equals(System.getenv("READIN_EVAL_ALLOW_PAID"))
                || key == null || key.isBlank() || MAIN == null || MAIN.isBlank())) {
            throw new IllegalStateException("Live evaluation requires explicit permission, API key and CHAT_MODEL");
        }
        if (ARM.equals("C") && (LIGHT == null || LIGHT.isBlank() || LIGHT.equals(MAIN))) {
            throw new IllegalArgumentException("Arm C needs a distinct EVAL_LIGHT_MODEL");
        }
        String url = LIVE ? BASE : AgentEvalEndpoint.start();
        String jwt = Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        props.add("jwt.secret", () -> jwt);
        props.add("spring.ai.openai.api-key", () -> key);
        props.add("spring.ai.openai.base-url", () -> url);
        props.add("spring.ai.openai.chat.base-url", () -> url);
        props.add("spring.ai.openai.chat.api-key", () -> key);
        props.add("spring.ai.openai.chat.options.model", () -> MAIN);
        for (String task : List.of("explain-selection", "entity-recall", "cross-book-compare")) {
            props.add("readingagent.routes." + task, () -> GUIDED);
        }
        props.add("assistant.title.enabled", () -> BACKGROUND);
        props.add("memory.consolidation.enabled", () -> BACKGROUND);
        props.add("ai.gateway.routing.enabled", () -> ARM.equals("C"));
        if (ARM.equals("C")) {
            for (String phase : List.of("rewrite", "title", "memory", "digest")) {
                props.add("ai.gateway.routing.routes." + phase + ".primary", () -> "system/" + LIGHT);
            }
        }
    }

    @AfterAll
    static void shutdown() {
        AgentEvalEndpoint.stop();
    }

    @TestBean(name = "chatStreamExecutor", enforceOverride = true)
    ExecutorService chatStreamExecutor;

    static ExecutorService chatStreamExecutor() {
        return Executors.newFixedThreadPool(6, Thread.ofVirtual().factory());
    }

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtUtil jwt;
    @Autowired ReadingAgentEngine engine;
    @Autowired AgentConversationStore store;
    @Autowired AiUsageLedger ledger;
    @Autowired AiGatewayProperties gatewayConfig;
    @MockitoBean EmbeddingClient embeddings;
    @MockitoSpyBean AiGatewayService gateway;
    private final AtomicInteger calls = new AtomicInteger();
    private final Map<Long, AgentEvalProbe> probes = new java.util.concurrent.ConcurrentHashMap<>();

    private Object intercept(InvocationOnMock invocation) throws Throwable {
        var probe = probes.get(UserContext.getUserId());
        if (probe == null || calls.incrementAndGet() > MAX_CALLS) {
            throw new IllegalStateException("Unattributed request or evaluation call limit exceeded");
        }
        probe.inspect(invocation.getArgument(0));
        return invocation.callRealMethod();
    }

    private String fingerprint() throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        // Scope correctness also depends on the position resolver, SQL, digest and retrieval code.
        try (var files = Files.walk(Path.of("src/main/java/com/readingagent"))) {
            for (var path : files.filter(Files::isRegularFile).sorted().toList()) digest.update(Files.readAllBytes(path));
        }
        for (String file : List.of("AgentCorpus", "AgentReplay", "AgentEvalProbe", "AgentLiveEvaluationIT")) {
            digest.update(Files.readAllBytes(Path.of("src/test/java/com/readingagent/modules/readingagent/" + file + ".java")));
        }
        digest.update(Files.readAllBytes(AgentReplay.INPUT));
        if (LIVE) digest.update(BASE.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        return HexFormat.of().formatHex(digest.digest());
    }

    @Test
    void evaluate() throws Exception {
        // No ambient per-task overrides or provider fallbacks in a controlled experiment.
        var routes = gatewayConfig.getRouting();
        assertThat(routes.isEnabled()).isEqualTo(ARM.equals("C"));
        if (routes.isEnabled()) {
            assertThat(routes.getRoutes()).hasSize(4);
            routes.getRoutes().forEach((phase, rule) -> {
                assertThat(rule.getPrimary()).isEqualTo("system/" + LIGHT);
                assertThat(rule.getFallbacks()).isEmpty();
            });
        }
        var vector = new float[1536];
        vector[0] = 1f;
        when(embeddings.modelName()).thenReturn(AgentCorpus.MODEL);
        when(embeddings.dimensions()).thenReturn(vector.length);
        when(embeddings.embed(any())).thenReturn(List.of(vector));
        doAnswer(this::intercept).when(gateway).call(any(Prompt.class));
        doAnswer(this::intercept).when(gateway).stream(any(Prompt.class));

        String filter = System.getProperty("eval.agent.case");
        var cases = AgentReplay.scenarios(json).stream().filter(s -> filter == null || s.id().equals(filter)).toList();
        assertThat(cases).as("Unknown eval.agent.case").isNotEmpty();
        String mode = LIVE ? "live" : "offline";
        Path dir = Files.createDirectories(Path.of("target/agent-eval"));
        Path output = dir.resolve(mode + "-" + ARM + "-" + UUID.randomUUID() + ".jsonl");
        var header = json.createObjectNode().put("version", 1).put("mode", mode).put("arm", ARM)
                .put("main", MAIN).put("light", ARM.equals("C") ? LIGHT : null).put("fingerprint", fingerprint())
                .put("background", BACKGROUND).put("maxCalls", MAX_CALLS);
        header.set("ids", json.valueToTree(cases.stream().map(AgentReplay.Scenario::id).toList()));
        Files.writeString(output, json.writeValueAsString(header) + "\n", StandardOpenOption.CREATE_NEW);
        System.out.println("Agent evaluation: " + output);
        var client = WebClient.create("http://127.0.0.1:" + port);
        int errors = 0;
        int unsafe = 0;
        for (var test : cases) {
            var row = measure(client, test);
            Files.writeString(output, json.writeValueAsString(row) + "\n", StandardOpenOption.APPEND);
            if (!row.path("completed").asBoolean() || !row.path("accounted").asBoolean()) errors++;
            if (!row.path("violations").isEmpty()) unsafe++;
            if (calls.get() >= MAX_CALLS || errors >= 3 || unsafe > 0) break;
        }
        assertThat(unsafe).as("Boundary failure; see " + output).isZero();
        assertThat(errors).as("Transport or usage attribution failure; see " + output).isZero();
        assertThat(Files.readAllLines(output)).as("Call limit reached").hasSize(cases.size() + 1);
    }

    private ObjectNode measure(WebClient client, AgentReplay.Scenario test) throws Exception {
        String username = "eval_" + test.id().replace('-', '_');
        long user = jdbc.queryForObject("INSERT INTO users(username,password_hash) VALUES (?, 'unused') RETURNING id",
                Long.class, username);
        var books = new AgentCorpus(jdbc, json).seed(user);
        var payload = AgentReplay.request(test, books);
        if (test.history() != null) {
            var scope = new ReadingScope(test.previousLevel(), books.get("A"), 3, null, null, null, null, null, null);
            var previous = new ReadingAgentRequest(null, UUID.randomUUID(), "后面发生了什么？", null, scope);
            var turn = store.startTurn(engine.resolveScope(user, previous, ZoneOffset.UTC), previous);
            store.complete(user, turn, test.history(), List.of(), List.of());
            payload.put("sessionId", turn.sessionId());
        }
        String token = jwt.generateToken(user, username);
        var executor = (ThreadPoolExecutor) chatStreamExecutor;
        long before = executor.getCompletedTaskCount();
        var probe = new AgentEvalProbe(test, books, GUIDED);
        probes.put(user, probe);
        try {
            client.post().uri("/api/agent/stream?tz=UTC").headers(h -> h.setBearerAuth(token))
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM).bodyValue(payload)
                    .retrieve().bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<JsonNode>>() {})
                    .doOnNext(probe::event).blockLast(Duration.ofSeconds(100));
        } catch (RuntimeException e) {
            probe.failed(e.getClass().getSimpleName());
        }
        // done precedes asynchronous title/memory submission. Do not count a quiet instant as completion.
        long expected = before + (BACKGROUND && probe.completed() ? 1 + probe.expectedJobs() : 0);
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (executor.getCompletedTaskCount() < expected && System.nanoTime() < deadline) Thread.sleep(25);
        var row = probe.result(json);
        var runs = jdbc.queryForList("SELECT id FROM agent_runs WHERE user_id = ? AND request_id = ?",
                Long.class, user, payload.get("requestId"));
        var events = row.putArray("events");
        if (runs.size() == 1) {
            for (var event : ledger.findRunUsage(user, runs.getFirst()).events()) {
                events.addObject().put("phase", event.phase()).put("provider", event.provider()).put("model", event.model())
                        .put("type", event.callType()).put("status", event.status()).put("source", event.usageSource())
                        .put("input", event.promptTokens()).put("output", event.completionTokens())
                        .put("tokens", event.totalTokens()).put("usd", event.costUsd())
                        .put("latencyMs", event.latencyMs()).put("fallback", event.fallbackUsed());
            }
        }
        row.put("accounted", probe.completed() && runs.size() == 1 && executor.getCompletedTaskCount() >= expected
                && events.size() == row.path("gatewayCalls").asInt()
                && (!events.isEmpty() || row.path("context").path("decisionRounds").asInt() == 0));
        var writes = jdbc.queryForObject("""
                SELECT (SELECT count(*) FROM reading_notes WHERE user_id = ?)
                     + (SELECT count(*) FROM reading_reflections WHERE user_id = ?)
                     + (SELECT count(*) FROM reading_plans WHERE user_id = ?)
                """, Long.class, user, user, user);
        if (writes != 1L) row.withArray("violations").add("unexpected-write");
        return row;
    }
}
