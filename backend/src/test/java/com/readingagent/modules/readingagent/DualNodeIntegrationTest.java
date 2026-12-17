package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.ReadingAgentApplication;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.scheduling.ClusterTasks;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ReadingScope;
import com.readingagent.modules.readingagent.service.AgentConversationStore;
import com.readingagent.modules.readingagent.service.AgentTurnRecovery;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import static org.assertj.core.api.Assertions.*;

/** Two real HTTP listeners, independent Spring singletons and pools, one disposable PostgreSQL. */
@Testcontainers
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DualNodeIntegrationTest {
    @Container static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>("pgvector/pgvector:pg17");
    private final HttpClient http=HttpClient.newHttpClient();
    private final ObjectMapper json=new ObjectMapper();
    private final String secret=Base64.getEncoder().encodeToString(io.jsonwebtoken.Jwts.SIG.HS256.key().build().getEncoded());
    private final AtomicInteger calls=new AtomicInteger();
    private final CountDownLatch entered=new CountDownLatch(1), release=new CountDownLatch(1);
    private HttpServer stub;
    private ServletWebServerApplicationContext a,b;
    private JdbcTemplate db;
    private String token;
    private long user;

    @BeforeAll void start() throws Exception {
        stub=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        stub.createContext("/v1/chat/completions",exchange->{
            calls.incrementAndGet();
            String body=new String(exchange.getRequestBody().readAllBytes(),StandardCharsets.UTF_8);
            if (body.contains("slow-case")) {
                entered.countDown();
                try { release.await(15,TimeUnit.SECONDS); }
                catch(InterruptedException ex) { Thread.currentThread().interrupt(); }
            }
            byte[] response="""
                    {"id":"fake","object":"chat.completion","created":1,"model":"gpt-4o-mini",
                    "choices":[{"index":0,"message":{"role":"assistant","content":"confirmed-answer"},"finish_reason":"stop"}],
                    "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}
                    """.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,response.length);
            try(var out=exchange.getResponseBody()) { out.write(response); }
        });
        stub.start();
        a=node();
        b=node();
        db=a.getBean(JdbcTemplate.class);
        var auth=login("shared_reader");
        user=auth.required("userId").asLong();
        token=auth.required("token").asText();
    }

    private ServletWebServerApplicationContext node() {
        String base="http://127.0.0.1:"+stub.getAddress().getPort();
        return (ServletWebServerApplicationContext)new SpringApplicationBuilder(ReadingAgentApplication.class)
                .registerShutdownHook(false).run("--server.port=0","--server.address=127.0.0.1",
                        "--spring.datasource.url="+PG.getJdbcUrl(),"--spring.datasource.username="+PG.getUsername(),
                        "--spring.datasource.password="+PG.getPassword(),"--jwt.secret="+secret,
                        "--spring.ai.openai.base-url="+base,"--spring.ai.openai.chat.base-url="+base,
                        "--spring.ai.openai.api-key=stub","--spring.ai.openai.chat.api-key=stub",
                        "--spring.ai.openai.embedding.base-url="+base,"--spring.ai.openai.embedding.api-key=stub",
                        "--spring.ai.openai.chat.options.model=gpt-4o-mini","--spring.ai.retry.max-attempts=1",
                        "--ai.gateway.budget.enabled=true","--ai.rate-limit.shared=true",
                        "--ai.rate-limit.max-concurrent-streams=2","--readingagent.heartbeat-ms=200",
                        "--chat.stream.timeout-ms=30000","--spring.rabbitmq.listener.simple.auto-startup=false",
                        "--pipeline.worker.enabled=false","--spring.ai.mcp.client.enabled=false");
    }

    @AfterAll void stop() {
        release.countDown();
        if (b!=null) b.close();
        if (a!=null) a.close();
        if (stub!=null) stub.stop(0);
        http.close();
    }

    private HttpRequest request(ServletWebServerApplicationContext node,String path,String auth,Object data) throws Exception {
        var builder=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+node.getWebServer().getPort()+"/api/"+path))
                .timeout(Duration.ofSeconds(35)).header("Content-Type","application/json");
        if (auth!=null) builder.header("Authorization","Bearer "+auth);
        if (data!=null) builder.POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(data)));
        return builder.build();
    }

    private String send(HttpRequest req,int expected) throws Exception {
        var res=http.send(req,HttpResponse.BodyHandlers.ofString());
        assertThat(res.statusCode()).as(req.uri().getPath()).isEqualTo(expected);
        return res.body();
    }

    private JsonNode login(String name) throws Exception {
        var credentials=Map.of("username",name,"password","test-reader-123");
        send(request(a,"auth/register",null,credentials),200);
        return json.readTree(send(request(a,"auth/login",null,credentials),200)).required("data");
    }

    @Test void cancelFromAnotherNodeAndRejectConflictingRequests() throws Exception {
        var id=UUID.randomUUID();
        var body=Map.of("requestId",id,"question","slow-case");
        String path="agent/requests/"+id;
        var pending=http.sendAsync(request(a,"agent/stream",token,body),HttpResponse.BodyHandlers.ofString());
        try {
            assertThat(entered.await(10,TimeUnit.SECONDS)).isTrue();
            assertThat(send(request(b,path,token,null),200)).contains("PENDING");
            assertThat(send(request(b,"agent/stream",token,body),200)).contains("409");
            String other=login("other_reader").required("token").asText();
            send(request(b,path+"/cancel",other,Map.of()),404);
            assertThat(send(request(b,path+"/cancel",token,Map.of()),200)).contains("CANCELLING");
            assertThat(pending.get(6,TimeUnit.SECONDS).body()).doesNotContain("event:done","confirmed-answer");
            assertThat(send(request(b,path,token,null),200)).contains("CANCELLED");
            assertThat(send(request(b,"agent/stream",token,body),200)).contains("410");
        } finally { release.countDown(); }
    }

    @Test void lostDoneReplaysWithoutProviderOrDoubleSettlement() throws Exception {
        var id=UUID.randomUUID();
        var body=Map.of("requestId",id,"question","fast-case");
        int start=calls.get();
        assertThat(send(request(a,"agent/stream",token,body),200)).contains("event:done","confirmed-answer");
        assertThat(send(request(b,"agent/stream",token,body),200)).contains("event:done","confirmed-answer");
        assertThat(send(request(b,"agent/stream",token,Map.of("requestId",id,"question","different")),200)).contains("409");
        assertThat(calls.get()).isEqualTo(start+1);
        assertThat(db.queryForObject("""
                SELECT count(*) FROM ai_budget_reservations r JOIN ai_usage_events u USING(call_id)
                WHERE r.request_id=? AND r.state='SETTLED' AND r.charged_tokens=15
                """,Integer.class,id)).isOne();
    }

    @Test void heartbeatsFenceForeignAndExpiredWriters() {
        var local=a.getBean(AgentConversationStore.class);
        var remote=b.getBean(AgentConversationStore.class);
        var req=new ReadingAgentRequest(null,UUID.randomUUID(),"lease",null,ReadingScope.library());
        var scope=a.getBean(ReadingAgentEngine.class).resolveScope(user,req,ZoneId.of("UTC"));
        var turn=local.startTurn(scope,req);
        Long[] ids={turn.answerId()};
        db.update("UPDATE chat_messages SET updated_at=now()-interval '1 day' WHERE id=?",turn.answerId());
        assertThat(remote.renew(ids)).isEmpty();
        assertThat(local.renew(ids)).containsExactly(turn.answerId());
        b.getBean(AgentTurnRecovery.class).reconcile();
        assertThat(remote.status(user,req.requestId()).state()).isEqualTo("PENDING");
        assertThatThrownBy(()->remote.complete(user,turn,"foreign",List.of(),List.of())).isInstanceOf(BusinessException.class);
        db.update("UPDATE chat_messages SET agent_lease_until=now()-interval '1 second' WHERE id=?",turn.answerId());
        assertThat(local.renew(ids)).isEmpty();
        assertThatThrownBy(()->local.complete(user,turn,"late",List.of(),List.of())).isInstanceOf(BusinessException.class);
        b.getBean(AgentTurnRecovery.class).reconcile();
        assertThat(remote.status(user,req.requestId()).state()).isEqualTo("FAILED");
    }

    @Test void rateLimitsAndScheduledScansAreShared() throws Exception {
        long reader=login("limit_reader").required("userId").asLong();
        var first=a.getBean(AiRateLimiter.class);
        var second=b.getBean(AiRateLimiter.class);
        try(var p=first.acquireStream(reader);var q=second.acquireStream(reader)) {
            assertThatThrownBy(()->second.acquireStream(reader)).isInstanceOf(BusinessException.class);
            p.close();
            p.close();
            try(var next=second.acquireStream(reader)) {
                assertThatThrownBy(()->first.acquireStream(reader)).isInstanceOf(BusinessException.class);
            }
        }
        for(int i=0;i<17;i++) first.checkRequest(reader);
        assertThatThrownBy(()->second.checkRequest(reader)).isInstanceOf(BusinessException.class);
        AtomicInteger count=new AtomicInteger();
        a.getBean(ClusterTasks.class).exclusive("demo",()->{
            count.incrementAndGet();
            b.getBean(ClusterTasks.class).exclusive("demo",count::incrementAndGet);
        });
        assertThat(count.get()).isOne();
    }
}
