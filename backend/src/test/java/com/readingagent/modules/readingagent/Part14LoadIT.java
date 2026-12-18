package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.common.storage.StoredObject;
import com.readingagent.common.util.JwtUtil;
import com.readingagent.modules.ai.gateway.*;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.config.RabbitMqNames;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.service.PipelineService;
import com.readingagent.modules.readingagent.service.AgentTurnRecovery;
import com.zaxxer.hikari.HikariDataSource;
import java.io.*;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.*;
import org.springframework.ai.chat.prompt.Prompt;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.*;
import org.testcontainers.utility.DockerImageName;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named="part14.run",matches="true")
@Testcontainers
@SpringBootTest(webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,properties={
        // Test resources shadow application.yml. Pin the production defaults for a reproducible run.
        "server.address=127.0.0.1","spring.datasource.hikari.maximum-pool-size=20",
        "spring.datasource.hikari.minimum-idle=2","spring.datasource.hikari.connection-timeout=5000",
        "spring.datasource.hikari.leak-detection-threshold=60000",
        "readingagent.stream.concurrency=64","readingagent.stream.queue-capacity=192",
        "spring.rabbitmq.listener.simple.auto-startup=true","pipeline.worker.enabled=true",
        "pipeline.messaging.enabled=true","pipeline.rabbit.initialize-on-startup=true",
        "pipeline.recovery.enabled=false","readingagent.routes.explain-selection=true",
        "spring.ai.openai.base-url=http://127.0.0.1:1","spring.ai.openai.api-key=stub",
        "spring.ai.openai.embedding.base-url=http://127.0.0.1:1","readingagent.mcp.enabled=false",
        "ai.rate-limit.shared=true","ai.rate-limit.max-requests-per-minute=500",
        "ai.rate-limit.max-concurrent-streams=250","ai.gateway.budget.enabled=true",
        "chat.stream.timeout-ms=30000","logging.level.com.readingagent=WARN"})
class Part14LoadIT {
    @Container @ServiceConnection static final PostgreSQLContainer<?> PG=new PostgreSQLContainer<>(
            DockerImageName.parse("readin-postgres:pg17-pgroonga").asCompatibleSubstituteFor("postgres"))
            .withSharedMemorySize(256L*1024*1024);
    @Container static final GenericContainer<?> MQ=new GenericContainer<>("rabbitmq:4.1-management")
            .withEnv("RABBITMQ_DEFAULT_USER","bench").withEnv("RABBITMQ_DEFAULT_PASS","ephemeral")
            .withExposedPorts(5672);

    @DynamicPropertySource static void properties(DynamicPropertyRegistry registry) {
        var key=Base64.getEncoder().encodeToString(io.jsonwebtoken.Jwts.SIG.HS256.key().build().getEncoded());
        registry.add("jwt.secret",()->key);
        registry.add("spring.rabbitmq.host",MQ::getHost);
        registry.add("spring.rabbitmq.port",()->MQ.getMappedPort(5672));
        registry.add("spring.rabbitmq.username",()->"bench");
        registry.add("spring.rabbitmq.password",()->"ephemeral");
    }

    @Autowired JdbcTemplate db;
    @Autowired HikariDataSource pool;
    @Autowired ObjectMapper json;
    @Autowired JwtUtil jwt;
    @Autowired PipelineService pipeline;
    @Autowired AmqpAdmin broker;
    @Autowired AgentTurnRecovery recovery;
    @Autowired com.readingagent.modules.readingagent.service.AgentConversationStore store;
    @Autowired com.readingagent.modules.readingagent.engine.ReadingAgentEngine engine;
    @Autowired BudgetReservations budget;
    @Autowired BookChunkMapper mapper;
    @LocalServerPort int port;
    @MockitoBean UserAiModelRouter router;
    @MockitoBean FileStorageService storage;
    @MockitoBean EmbeddingClient embeddings;

    private static final String QUOTE="This paragraph contains a synthetic example for the isolated reading test.";
    private final ObjectNode report=new ObjectMapper().createObjectNode();
    private final List<Map<String,Object>> readers=new ArrayList<>();
    private final AtomicInteger calls=new AtomicInteger();

    private long reader() {
        return db.queryForObject("INSERT INTO users(username,password_hash) VALUES (?,'unused') RETURNING id",
                Long.class,"bench_"+UUID.randomUUID());
    }

    private long book(long user) {
        String key=UUID.randomUUID().toString().replace("-","");
        return db.queryForObject("""
                INSERT INTO books(user_id,title,original_filename,object_key,file_hash,file_size)
                VALUES (?,'bench','test.epub',?,?,4096) RETURNING id
                """,Long.class,user,key,key+key);
    }

    private void setup() {
        var model=mock(ChatModel.class);
        when(router.resolveRoute(any(),any())).thenReturn(new AiRoutePlan(
                new AiRoutePlan.ModelEndpoint("stub","gpt-4o-mini",model,false,false),List.of()));
        when(model.stream(any(Prompt.class))).thenAnswer(inv->{
            calls.incrementAndGet();
            return Flux.interval(Duration.ofMillis(120),Duration.ofMillis(40)).take(3).map(i->
                    new ChatResponse(List.of(new Generation(new AssistantMessage(i==2?"load-end":"part "))),
                            ChatResponseMetadata.builder().model("gpt-4o-mini").usage(new DefaultUsage(120,10)).build()));
        });
        for (int i=0;i<200;i++) {
            long user=reader(), book=book(user);
            db.update("INSERT INTO parse_jobs(user_id,book_id,status,total_chunks,embedding_model) VALUES (?,?,'READY',1,'lexical-only')",user,book);
            db.update("""
                    INSERT INTO book_chunks(user_id,book_id,chunk_index,chapter_title,anchor_json,content,embedding_model,section_role)
                    VALUES (?,?,0,'One','{"spineIndex":1,"chunkIndex":0}',?,'lexical-only','BODY')
                    """,user,book,QUOTE);
            readers.add(Map.of("book",book,"jwt",jwt.generateToken(user,"bench")));
        }
    }

    private ObjectNode runK6(int vus,int iterations,boolean duplicate) throws Exception {
        String prefix=UUID.randomUUID().toString().substring(0,24);
        var fixture=Map.of("users",readers.subList(0,vus),"quote",QUOTE,"prefix",prefix,"duplicate",duplicate,
                "vus",vus,"iterations",iterations,"url","http://host.docker.internal:"+port+"/api/agent/stream");
        String code=Files.readString(Path.of("../eval/part14/sse.js")).replace("__FIXTURE__",json.writeValueAsString(fixture));
        var cpu=(com.sun.management.OperatingSystemMXBean)ManagementFactory.getOperatingSystemMXBean();
        long start=cpu.getProcessCpuTime();
        int baseline=calls.get();
        var p=new ProcessBuilder("docker","run","--rm","-i","grafana/k6:1.2.3","run","--quiet","-")
                .redirectError(ProcessBuilder.Redirect.INHERIT).start();
        int active=0,waiting=0;
        long heap=0;
        try {
            try(var out=p.getOutputStream()) { out.write(code.getBytes(StandardCharsets.UTF_8)); }
            long deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(140);
            while (!p.waitFor(25,TimeUnit.MILLISECONDS)) {
                if (System.nanoTime()>deadline) throw new TimeoutException("k6");
                var bean=pool.getHikariPoolMXBean();
                active=Math.max(active,bean.getActiveConnections());
                waiting=Math.max(waiting,bean.getThreadsAwaitingConnection());
                heap=Math.max(heap,ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
            }
            assertThat(p.exitValue()).isZero();
            var line=p.inputReader().lines().filter(s->s.startsWith("P14 ")).findFirst().orElseThrow();
            var result=(ObjectNode)json.readTree(line.substring(4));
            result.put("peakPool",active).put("peakWaiting",waiting).put("peakHeapMiB",heap/1048576)
                    .put("jvmCpuMs",(cpu.getProcessCpuTime()-start)/1000000).put("modelCalls",calls.get()-baseline);
            result.put("pending",count("SELECT count(*) FROM chat_messages WHERE status='PENDING'"));
            result.put("livePermits",count("SELECT count(*) FROM ai_admissions WHERE active_until>now()"));
            result.put("unsettled",count("SELECT count(*) FROM ai_budget_reservations WHERE state NOT IN ('SETTLED','RELEASED')"));
            System.out.println("P14 "+result);
            return result;
        } finally { if (p.isAlive()) p.destroyForcibly(); }
    }

    private int count(String sql) { return db.queryForObject(sql,Integer.class); }

    @Test void run() throws Exception {
        assertThat(db.queryForObject("SELECT current_database()",String.class)).isEqualTo(PG.getDatabaseName());
        assertThat(count("SELECT count(*) FROM users")).isZero();
        setup();
        report.put("poolSize", pool.getMaximumPoolSize());
        var waves=report.putArray("sse");
        var warm=runK6(2,1,false);
        assertThat(warm.path("done").asInt()).as("warm-up").isEqualTo(2);
        for(int vus:List.of(10,50,100,200)) {
            waves.add(runK6(vus,3,false));
            save();
        }
        var duplicate=runK6(50,1,true);
        report.set("idempotency",duplicate);
        save();
        assertThat(duplicate.path("modelCalls").asInt()).isOne();
        contention();
        parseBatch();
        new RetrievalBench(db,mapper,json).run(report);
        save();
    }

    private void save() throws Exception {
        String name=System.getProperty("part14.label","baseline");
        if (!name.matches("[a-z0-9-]{1,32}")) throw new IllegalArgumentException();
        json.writerWithDefaultPrettyPrinter().writeValue(Path.of("target","part14-"+name+".json").toFile(),report);
    }

    private void contention() throws Exception {
        long user=reader();
        var winners=new AtomicInteger();
        var loads=new AtomicInteger();
        var cache=new QueryEmbeddingCache();
        when(embeddings.modelName()).thenReturn("stub");
        when(embeddings.embed(anyList())).thenAnswer(inv->{
            loads.incrementAndGet();
            Thread.sleep(150);
            float[] v=new float[1536];
            v[0]=1;
            return List.of(v);
        });
        long start=System.nanoTime();
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var gate=new CountDownLatch(1);
            var attempts=java.util.stream.IntStream.range(0,100).mapToObj(i->pool.submit(()->{
                gate.await();
                cache.embedQueryVectorJson(embeddings,"same cold query");
                try {
                    budget.reserve(user,AiCallContext.Snapshot.empty(),"gpt-4o-mini",false,8000,2000);
                    winners.incrementAndGet();
                } catch (BusinessException denied) { assertThat(denied.getCode()).isEqualTo(429); }
                return true;
            })).toList();
            gate.countDown();
            for (var attempt:attempts) attempt.get(40,TimeUnit.SECONDS);
        }
        assertThat(winners.get()).isEqualTo(20);
        report.putObject("contention").put("requests",100).put("admitted",winners.get()).put("coldLoads",loads.get())
                .put("elapsedMs",(System.nanoTime()-start)/1000000);
        db.update("UPDATE ai_budget_reservations SET expires_at=now()-interval '1 minute' WHERE state='RESERVED'");
        budget.expire();
        for(int i=0;i<80;i++) {
            var request=new com.readingagent.modules.readingagent.model.ReadingAgentRequest(
                    null,UUID.randomUUID(),"abandoned",null,null);
            store.startTurn(engine.resolveScope(user,request,java.time.ZoneOffset.UTC),request);
        }
        assertThat(db.update("""
                UPDATE chat_messages SET agent_lease_until=now()-interval '1 second'
                WHERE status='PENDING' AND user_id=? AND agent_owner IS NOT NULL
                """,user)).isEqualTo(80);
        start=System.nanoTime();
        recovery.reconcile();
        report.putObject("recovery").put("rows",80).put("elapsedMs",(System.nanoTime()-start)/1000000)
                .put("remaining",count("SELECT count(*) FROM chat_messages WHERE status='PENDING'"));
        save();
    }

    private void parseBatch() throws Exception {
        var bytes=new ByteArrayOutputStream();
        try(var zip=new ZipOutputStream(bytes)) {
            for (var e:Map.of("META-INF/container.xml","<container><rootfiles><rootfile full-path='book.opf'/></rootfiles></container>",
                    "book.opf","<package><manifest><item id='c' href='c.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='c'/></spine></package>",
                    "c.xhtml","<html><body><h1>Chapter 1</h1><p>"+QUOTE.repeat(80)+"</p></body></html>").entrySet()) {
                zip.putNextEntry(new ZipEntry(e.getKey()));
                zip.write(e.getValue().getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        when(storage.download(anyString())).thenAnswer(inv->new StoredObject(new ByteArrayInputStream(bytes.toByteArray()),bytes.size(),"application/epub+zip"));
        when(embeddings.dimensions()).thenReturn(1536);
        doAnswer(inv->{
            Thread.sleep(30);
            return inv.getArgument(0,List.class).stream().map(s->{float[] v=new float[1536];v[0]=1;return v;}).toList();
        }).when(embeddings).embed(anyList());
        long user=reader(),start=System.nanoTime();
        int peak=0;
        for(int i=0;i<24;i++) pipeline.enqueueBook(user,book(user));
        while (db.queryForObject("SELECT count(*) FROM parse_jobs WHERE user_id=? AND status='READY'",Integer.class,user)<24) {
            var q=broker.getQueueInfo(RabbitMqNames.PARSE_QUEUE);
            if(q!=null) peak=Math.max(peak,q.getMessageCount());
            if (System.nanoTime()-start>TimeUnit.SECONDS.toNanos(60)) throw new TimeoutException("queue");
            Thread.sleep(50);
        }
        report.putObject("pipeline").put("books",24).put("peakQueued",peak).put("elapsedMs",(System.nanoTime()-start)/1000000)
                .put("chunks",db.queryForObject("SELECT count(*) FROM book_chunks WHERE user_id=?",Integer.class,user));
        save();
    }
}
