package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.ai.gateway.AiGatewayService;
import com.readingagent.modules.memory.repository.ReaderMemoryRepository;
import com.readingagent.modules.memory.service.MemoryConsolidator;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.memory.service.ReaderMemoryBriefService;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.service.AgentConversationStore;
import com.readingagent.modules.reflection.service.ReflectionOriginService;
import io.jsonwebtoken.Jwts;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.time.ZoneId;
import java.util.*;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.mockito.invocation.InvocationOnMock;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.reactive.function.client.WebClient;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

/** Explicit opt-in only. The launcher supplies a disposable database clone, never an application URL. */
@EnabledIfSystemProperty(named="part7.run", matches="true")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "chat.stream.timeout-ms=90000", "spring.ai.retry.max-attempts=1",
        "readingagent.mcp.enabled=false", "rag.rerank.base-url=", "spring.ai.mcp.client.enabled=false",
        "ai.rate-limit.enabled=false", "spring.ai.openai.chat.options.temperature=0",
        "assistant.title.enabled=false", "memory.consolidation.enabled=false", "ai.gateway.routing.enabled=false",
        "spring.flyway.enabled=false", "storage.s3.endpoint=http://127.0.0.1:1"
})
@AutoConfigureMockMvc
class Part7RunIT {
    static final boolean BGE = Boolean.parseBoolean(System.getenv("P7_BGE"));
    static final boolean ABLATE = Boolean.parseBoolean(System.getenv("P7_ABLATE"));
    static final String MODEL = "BAAI/bge-base-zh-v1.5";
    static final String INSTRUCTION = "为这个句子生成表示以用于检索相关文章：";
    static final boolean LIVE = "live".equals(System.getenv("P7_MODE"));
    static final String DATABASE = System.getenv("P7_DB");
    static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    @DynamicPropertySource
    static void config(DynamicPropertyRegistry p) {
        if (DATABASE == null || !DATABASE.matches("p7_run_[a-f0-9]{24}")) throw new IllegalArgumentException("clone required");
        String port = "full".equals(System.getenv("P7_FIXTURE")) ? "15438" : "15437";
        p.add("spring.datasource.url", () -> "jdbc:postgresql://127.0.0.1:"+port+"/"+DATABASE);
        p.add("spring.datasource.username", () -> "eval_owner");
        p.add("spring.datasource.password", () -> System.getenv("P7_DB_PASSWORD"));
        String jwt = Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        p.add("jwt.secret", () -> jwt);
        String base = LIVE ? System.getenv("P7_BRIDGE") : AgentEvalEndpoint.start();
        if (!base.matches("http://127[.]0[.]0[.]1:[0-9]+")) throw new IllegalArgumentException("local bridge required");
        for (String prefix : List.of("spring.ai.openai.", "spring.ai.openai.chat.")) {
            p.add(prefix+"api-key", () -> LIVE ? System.getenv("P7_TOKEN") : "offline");
            p.add(prefix+"base-url", () -> base);
        }
        p.add("spring.ai.openai.chat.options.model", () -> System.getenv("P7_MODEL"));
        var enabled = Arrays.asList(System.getenv("P7_FLAGS").split(","));
        p.add("retrieval.passage-bigrams",() -> enabled.contains("passage-bigrams"));
        p.add("retrieval.hybrid-bigrams",() -> enabled.contains("hybrid-bigrams"));
        p.add("retrieval.multi-stage",() -> enabled.contains("multi-stage"));
        p.add("readingagent.evidence-plan",() -> enabled.contains("evidence-plan"));
        p.add("retrieval.independent-needs",() -> enabled.contains("independent-needs"));
        p.add("retrieval.parent-context",() -> enabled.contains("parent-context"));
        p.add("retrieval.multi-query",() -> enabled.contains("multi-query"));
        p.add("retrieval.child-windows",() -> enabled.contains("child-windows"));
        if (enabled.stream().anyMatch(f -> f.endsWith("-encoder")) || enabled.contains("local-ranker")) {
            if (LIVE && !enabled.contains("local-ranker") || !BGE || ABLATE) throw new IllegalArgumentException("invalid rerank experiment");
            p.add("rag.rerank.base-url", () -> "http://127.0.0.1:15439");
            p.add("rag.rerank.model", () -> "BAAI/bge-reranker-base");
            p.add("rag.rerank.timeout-ms", () -> "30000");
            p.add("rag.rerank.strict", () -> "true");
        }
        for (String route : List.of("direct-stats","entity-recall","explain-selection","cross-book-compare")) {
            p.add("readingagent.routes."+route, () -> enabled.contains(route));
        }
    }
    @AfterAll static void stop() { if (!LIVE) AgentEvalEndpoint.stop(); }

    @Autowired JdbcTemplate db;
    @Autowired ObjectMapper json;
    @Autowired AgentConversationStore store;
    @Autowired MemoryService memories;
    @Autowired ReaderMemoryBriefService briefs;
    @Autowired ReflectionOriginService origins;
    @Autowired TransactionTemplate tx;
    @Autowired org.apache.ibatis.session.SqlSessionFactory sessions;
    @Autowired com.readingagent.modules.rag.service.RagRetrievalService rag;
    @Autowired com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper retrievalMapper;
    @Autowired com.readingagent.modules.cache.QueryEmbeddingCache queryCache;
    @Autowired com.readingagent.modules.retrieval.service.LexicalSearchCapability lexical;
    @Autowired com.readingagent.modules.readingagent.tool.ScopeAwareToolBinder binder;
    @Autowired MockMvc mvc;
    @MockitoSpyBean ReadingAgentEngine engine;
    @MockitoSpyBean AiGatewayService gateway;
    @MockitoSpyBean ReaderMemoryRepository memoryRepo;
    @MockitoBean EmbeddingClient embeddings;
    @MockitoBean MemoryConsolidator consolidator;
    @LocalServerPort int port;

    WebClient http;
    JsonNode plan;
    volatile Part7Turn active;
    final Map<String,String> tokens = new HashMap<>();
    final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);

    private Object intercept(InvocationOnMock call) throws Throwable {
        var turn = Objects.requireNonNull(active);
        if (turn.cancel) {
            entered.countDown();
            release.await(15, TimeUnit.SECONDS);
            throw new java.util.concurrent.CancellationException("fixture cancelled");
        }
        turn.inspect(call.getArgument(0, Prompt.class));
        return call.callRealMethod();
    }

    @Test
    void run() throws Exception {
        if (!DATABASE.equals(db.queryForObject("SELECT current_database()", String.class))) throw new IllegalStateException();
        // The sealed dump predates newer operational tables. Migrate only the verified disposable clone.
        org.flywaydb.core.Flyway.configure().dataSource(db.getDataSource()).load().migrate();
        Path path = Path.of(System.getenv("P7_OUTPUT"));
        plan = json.readTree(path.resolve("plan.json").toFile());
        if (BGE) {
            var local = WebClient.create("http://127.0.0.1:8081");
            var info = local.get().uri("/info").retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(10));
            if (!MODEL.equals(info.path("model_id").asText()) || !Boolean.TRUE.equals(db.queryForObject("""
                    SELECT bool_and(embedding_model=? AND embedding IS NOT NULL AND abs(vector_norm(embedding)-1)<0.0001)
                    FROM book_chunks
                    """,Boolean.class,MODEL))) throw new IllegalStateException("BGE fixture or model mismatch");
            when(embeddings.modelName()).thenReturn(MODEL);
            when(embeddings.dimensions()).thenReturn(1536);
            when(embeddings.queryInstruction()).thenReturn(INSTRUCTION);
            when(embeddings.embed(anyList())).thenAnswer(inv -> {
                List<String> inputs=inv.getArgument(0);
                active.embeddingRequests.incrementAndGet();
                try {
                    var data=local.post().uri("/embed").bodyValue(Map.of("inputs",inputs,"truncate",true,"normalize",true))
                            .retrieve().bodyToMono(float[][].class).block(Duration.ofSeconds(45));
                    if (data.length!=inputs.size()) throw new IllegalStateException("embedding count mismatch");
                    return Arrays.stream(data).map(v->{
                        if (v.length!=768) throw new IllegalStateException("embedding dimension mismatch");
                        double norm=0;
                        for (float x:v) norm+=x*x;
                        if (!(Math.abs(norm-1)<0.0001)) throw new IllegalStateException("invalid BGE vector");
                        return Arrays.copyOf(v,1536);
                    }).toList();
                } catch (RuntimeException e) {
                    active.embeddingFailed=true;
                    throw new IllegalStateException("local BGE unavailable",e);
                }
            });
        }
        http = WebClient.builder().baseUrl("http://127.0.0.1:"+port)
                .codecs(c -> c.defaultCodecs().maxInMemorySize(2_000_000)).build();
        var access = json.readTree(Path.of(System.getenv("P7_ACCESS")).toFile()).required("users");
        for (var account : access.properties()) {
            String name = account.getKey();
            String token = http.post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(Map.of("username",name,"password",account.getValue().asText()))
                    .retrieve().bodyToMono(JsonNode.class).block(Duration.ofSeconds(15)).required("data").required("token").asText();
            tokens.put(name, token);
        }
        doAnswer(this::intercept).when(gateway).call(any(Prompt.class));
        doAnswer(this::intercept).when(gateway).stream(any(Prompt.class));
        doAnswer(inv -> {
            active.historySize = inv.getArgument(3, List.class).size();
            var result = (ReadingAgentEngine.ExecutionResult) inv.callRealMethod();
            active.execution = result;
            return result;
        }).when(engine).execute(any(), anyLong(), any(), anyList(), anyLong(), any(), any(), any(), anyLong());
        doAnswer(inv -> {
            var result = (List<?>) inv.callRealMethod();
            active.recalled = json.valueToTree(result);
            return result;
        }).when(memoryRepo).recall(anyLong(),anyString(),any(),any(),anyInt());
        doAnswer(inv -> {
            var result = (List<?>) inv.callRealMethod();
            active.recalled = json.valueToTree(result);
            return result;
        }).when(memoryRepo).recallPreferences(anyLong(),anyString());
        var reset = new Part7Reset(db);
        for (var test : plan.required("cases")) {
            String id = test.required("id").asText();
            if (!id.matches("[a-z]+-[0-9]{2}")) throw new IllegalArgumentException("invalid case id");
            if (Files.exists(path.resolve("stop"))) break;
            active = new Part7Turn(this, test);
            long start = System.nanoTime();
            try {
                active.run();
            } catch (Exception | AssertionError error) {
                active.row.put("error",error.getClass().getSimpleName());
                if (!"BLOCKED".equals(active.row.path("status").asText())) active.row.put("status","ERROR");
            }
            active.row.put("elapsedMs",(System.nanoTime()-start)/1_000_000);
            active.usage();
            var row = active.row;
            var tmp = path.resolve(id+".tmp");
            Files.writeString(tmp, json.writeValueAsString(row));
            Files.move(tmp,path.resolve(id+".json"),StandardCopyOption.ATOMIC_MOVE);
            System.out.println("part7 "+id+" "+row.path("status").asText());
            if (row.path("unsafe").asBoolean()) break;
            if (row.path("status").asText().equals("ERROR") && !active.terminal) break;
            reset.restore();
            clearInvocations(engine, gateway, memoryRepo, embeddings);
            active = null;
        }
    }

    void stream(Part7Turn t, JsonNode request) {
        http.post().uri("/api/agent/stream?tz={tz}",ZONE.getId())
                .headers(h -> h.setBearerAuth(t.token())).contentType(MediaType.APPLICATION_JSON).bodyValue(request)
                .accept(MediaType.TEXT_EVENT_STREAM).retrieve()
                .bodyToFlux(new ParameterizedTypeReference<ServerSentEvent<JsonNode>>() {})
                .doOnNext(t::event).blockLast(Duration.ofSeconds(105));
    }

    void abort(Part7Turn turn, JsonNode request) throws Exception {
        turn.cancel = true;
        try {
            var result = mvc.perform(post("/api/agent/stream")
                    .header("Authorization", "Bearer "+turn.token())
                    .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                    .content(json.writeValueAsString(request))).andReturn();
            if (!entered.await(8, TimeUnit.SECONDS)) throw new IllegalStateException("did not reach gateway");
            ((MockAsyncContext) result.getRequest().getAsyncContext()).complete();
        } finally {
            release.countDown();
            turn.cancel = false;
        }
    }
}
