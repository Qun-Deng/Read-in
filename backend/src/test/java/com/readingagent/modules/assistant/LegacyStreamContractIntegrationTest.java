package com.readingagent.modules.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.assistant.agent.AssistantAnswerGenerator;
import com.readingagent.modules.assistant.agent.AssistantSkill;
import com.readingagent.modules.assistant.agent.AssistantSessionTitleGenerator;
import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.service.AssistantConversationStore;
import io.jsonwebtoken.Jwts;
import jakarta.servlet.AsyncEvent;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockAsyncContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import reactor.core.publisher.Flux;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class LegacyStreamContractIntegrationTest {
    @Container @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        String secret = Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        registry.add("jwt.secret", () -> secret);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired AssistantConversationStore store;
    @MockitoBean AssistantSkill skill;
    @MockitoBean AssistantAnswerGenerator generator;
    @MockitoBean AssistantSessionTitleGenerator titles;
    @MockitoBean com.readingagent.modules.pipeline.embedding.EmbeddingClient embeddings;

    private final UUID id = UUID.randomUUID();
    private long user;
    private String bearer;

    @BeforeEach
    void login() throws Exception {
        String body = json.writeValueAsString(Map.of("username", "legacy_" + id.toString().substring(0, 8),
                "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn().getResponse();
        var data = json.readTree(response.getContentAsByteArray()).path("data");
        user = data.path("userId").asLong();
        bearer = "Bearer " + data.path("token").asText();
    }

    @Test
    void pendingRetryDoesNotRunAndOldCompletedAnswerReplaysWithoutOptionalFields() throws Exception {
        var owner = store.startTurn(user, null, id, "question");
        assertThat(response()).contains("event:meta", "event:error", "409").doesNotContain("event:context");
        store.complete(user, owner, "stored", List.of(), List.of());
        assertThat(response()).contains("event:done", "\"answer\":\"stored\"").doesNotContain("event:token");
        var answer = store.conversation(user, owner.sessionId()).messages().getLast();
        assertThat(answer.usage()).isNull();
        assertThat(answer.steps()).isEmpty();
        assertThat(answer.choices()).isEmpty();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM agent_runs WHERE request_id=?", Integer.class, id))
                .isZero();
        verifyNoInteractions(skill, generator);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void closingAnActiveSubscriptionSettlesOnlyItsOwnTurn(boolean timeout) throws Exception {
        var subscribed = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        when(skill.gather(any(), any(), anyString(), anyList(), any(), any(), any()))
                .thenReturn(new AssistantSkill.Gathered(new AssistantContext(List.of(), List.of()), false, 0));
        var invocation = new AtomicReference<AiCallContext.Snapshot>();
        when(generator.stream(anyString(), anyList(), any())).thenAnswer(call -> {
            invocation.set(AiCallContext.current());
            return Flux.just("partial").concatWith(Flux.<String>never()
                    .doOnSubscribe(s -> subscribed.countDown()).doOnCancel(cancelled::countDown));
        });
        var async = (MockAsyncContext) start().getRequest().getAsyncContext();
        assertThat(subscribed.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(invocation.get().requestId()).isEqualTo(id);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM agent_runs WHERE user_id=? AND request_id=? AND session_id=? AND id=?
                """, Integer.class, user, id, invocation.get().sessionId(), invocation.get().runId())).isOne();
        if (timeout) {
            for (var listener : List.copyOf(async.getListeners())) listener.onTimeout(new AsyncEvent(async));
        }
        async.complete();
        assertThat(cancelled.await(5, TimeUnit.SECONDS)).isTrue();
        // Cancellation wakes the delivery worker; the servlet callback no longer writes to JDBC.
        await().atMost(5, TimeUnit.SECONDS).untilAsserted(() -> assertThat(jdbc.queryForList("""
                SELECT a.status || ':' || r.status FROM chat_messages a
                JOIN agent_runs r USING (user_id, session_id, request_id)
                WHERE a.user_id=? AND a.request_id=? AND a.role='ASSISTANT'
                """, String.class, user, id)).containsExactly(timeout ? "FAILED:FAILED" : "FAILED:CANCELLED"));
        assertThat(response()).contains("event:error", "409").doesNotContain("event:done");
        verify(generator).stream(anyString(), anyList(), any());
    }

    private MvcResult start() throws Exception {
        return mvc.perform(post("/api/assistant/stream").header("Authorization", bearer)
                        .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                        .content(json.writeValueAsString(Map.of("requestId", id, "question", "question"))))
                .andExpect(request().asyncStarted()).andReturn();
    }

    private String response() throws Exception {
        var pending = start();
        pending.getAsyncResult(10_000);
        return mvc.perform(asyncDispatch(pending)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }
}
