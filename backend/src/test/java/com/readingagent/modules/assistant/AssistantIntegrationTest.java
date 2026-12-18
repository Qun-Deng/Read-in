package com.readingagent.modules.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.List;
import java.nio.charset.StandardCharsets;
import com.readingagent.modules.assistant.agent.AssistantAnswerGenerator;
import com.readingagent.modules.assistant.agent.AssistantPlanner;
import com.readingagent.modules.assistant.agent.AssistantSessionTitleGenerator;
import com.readingagent.modules.assistant.service.AssistantSessionTitleService;
import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.AssistantPlan;
import com.readingagent.modules.assistant.model.AssistantPlan.ToolName;
import com.readingagent.modules.assistant.model.AssistantPlan.ToolRequest;
import org.mockito.ArgumentCaptor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;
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
import org.springframework.test.web.servlet.ResultActions;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class AssistantIntegrationTest {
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
    @Autowired AssistantSessionTitleService titleService;
    @MockitoBean AssistantPlanner planner;
    @MockitoBean AssistantAnswerGenerator generator;
    @MockitoBean AssistantSessionTitleGenerator titleGenerator;
    @MockitoBean com.readingagent.modules.cache.QueryEmbeddingCache queryEmbeddings;
    @MockitoBean com.readingagent.modules.plan.replan.PlanReplanService replans;

    @Test
    void answersFromTheLibraryWithCitationsAndKeepsTheConversation() throws Exception {
        AuthenticatedUser reader = registerAndLogin("asst_a_" + shortId());
        AuthenticatedUser stranger = registerAndLogin("asst_b_" + shortId());
        long nightFlight = seedBook(reader.id(), "夜航西飞");
        long cities = seedBook(reader.id(), "看不见的城市");
        long note = jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title)
                VALUES (?, ?, 'epubcfi(/6/4)', '独自飞行，是一种孤独而又完整的体验', '孤独让人完整', 'YELLOW', '第三章')
                RETURNING id
                """, Long.class, reader.id(), nightFlight);
        jdbc.update("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, color) VALUES (?, ?, 'epubcfi(/6/6)', '城市的记忆', 'BLUE')
                """, reader.id(), cities);
        long reflection = jdbc.queryForObject("""
                INSERT INTO reading_reflections (user_id, book_id, spine_index, chapter_title, content)
                VALUES (?, ?, 2, '第二章', '每座城市都藏着一个孤独的旅人') RETURNING id
                """, Long.class, reader.id(), cities);
        long concept = jdbc.queryForObject("""
                INSERT INTO knowledge_concepts (user_id, name, normalized_name) VALUES (?, '孤独', '孤独') RETURNING id
                """, Long.class, reader.id());
        long source = jdbc.queryForObject("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id, indexed_at)
                VALUES (?, ?, 'NOTE', ?, now()) RETURNING id
                """, Long.class, reader.id(), nightFlight, note);
        jdbc.update("INSERT INTO knowledge_mentions (source_id, concept_id, user_id) VALUES (?, ?, ?)",
                source, concept, reader.id());

        when(planner.plan(anyString(), anyList())).thenReturn(new AssistantPlan(List.of(
                new ToolRequest(ToolName.SEARCH_NOTES, "孤独", null),
                new ToolRequest(ToolName.READING_OVERVIEW, null, null),
                new ToolRequest(ToolName.CONCEPT_GRAPH, null, "孤独")), false));
        when(generator.stream(anyString(), anyList(), any())).thenReturn(
                Flux.just("两本书都写到了孤独[N1]", "，你的札记也提到了[R1][N9]。"));

        UUID requestId = UUID.randomUUID();
        String body = ask(reader, null, requestId, "我读的书里怎么写孤独？");
        assertThat(body).contains("event:meta", "event:step", "event:context", "event:token", "event:done");
        // Live citation filtering drops invented [N9] both in streamed tokens and in the final answer.
        assertThat(body).doesNotContain("[N9]");
        String done = body.substring(body.indexOf("event:done"));
        assertThat(done).contains("\"answer\":\"两本书都写到了孤独[N1]，你的札记也提到了[R1]。\"").doesNotContain("N9");

        // Verify StateGraph execution trace is persisted in agent_runs & agent_run_steps.
        Map<String, Object> runRow = jdbc.queryForMap(
                "SELECT id, status, mode, tool_calls, evidence_count FROM agent_runs WHERE user_id = ? AND request_id = ?",
                reader.id(), requestId);
        assertThat(runRow.get("status")).isEqualTo("COMPLETED");
        assertThat(runRow.get("mode")).isEqualTo("IDEA_SYNTHESIS");
        assertThat(((Number) runRow.get("tool_calls")).intValue()).isEqualTo(3);
        assertThat(((Number) runRow.get("evidence_count")).intValue()).isEqualTo(2);
        Integer stepCount = jdbc.queryForObject(
                "SELECT COUNT(*) FROM agent_run_steps WHERE run_id = ? AND user_id = ?",
                Integer.class, ((Number) runRow.get("id")).longValue(), reader.id());
        assertThat(stepCount).isGreaterThanOrEqualTo(5);

        ArgumentCaptor<AssistantContext> context = ArgumentCaptor.forClass(AssistantContext.class);
        verify(generator).stream(anyString(), anyList(), context.capture());
        assertThat(context.getValue().evidence()).extracting(item -> item.label())
                .containsExactly("N1", "R1");
        assertThat(context.getValue().evidence().getFirst().noteId()).isEqualTo(note);
        assertThat(context.getValue().evidence().get(1).reflectionId()).isEqualTo(reflection);
        assertThat(context.getValue().facts()).anyMatch(fact -> fact.contains("书架共 2 本书"))
                .anyMatch(fact -> fact.contains("目前没有进行中的阅读计划"))
                .anyMatch(fact -> fact.contains("提到「孤独」"));

        long sessionId = jdbc.queryForObject(
                "SELECT id FROM chat_sessions WHERE user_id = ? AND scope = 'LIBRARY'", Long.class, reader.id());
        mvc.perform(get("/api/assistant/sessions").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data[0].id").value(sessionId))
                .andExpect(jsonPath("$.data[0].preview").value("我读的书里怎么写孤独？"))
                .andExpect(jsonPath("$.data[0].questionCount").value(1));
        mvc.perform(get("/api/assistant/sessions/{id}", sessionId).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data.messages", hasSize(2)))
                .andExpect(jsonPath("$.data.messages[1].status").value("COMPLETED"))
                .andExpect(jsonPath("$.data.messages[1].citations[*].label", contains("N1", "R1")))
                .andExpect(jsonPath("$.data.messages[1].citations[0].bookTitle").value("夜航西飞"))
                .andExpect(jsonPath("$.data.messages[1].citations[0].cfi").value("epubcfi(/6/4)"))
                .andExpect(jsonPath("$.data.messages[1].citations[1].type").value("REFLECTION"))
                .andExpect(jsonPath("$.data.messages[1].citations[1].spineIndex").value(2));

        // Retrying the same request replays the stored answer without asking the model again.
        assertThat(ask(reader, null, requestId, "我读的书里怎么写孤独？")).contains("event:done", "[R1]");
        verify(generator, times(1)).stream(anyString(), anyList(), any());

        // Follow-ups carry history; strangers cannot see or continue the conversation.
        when(generator.stream(anyString(), anyList(), any())).thenReturn(Flux.just("好的。"));
        ask(reader, sessionId, UUID.randomUUID(), "再多说一点");
        ArgumentCaptor<List> history = ArgumentCaptor.forClass(List.class);
        verify(planner, times(2)).plan(anyString(), history.capture());
        assertThat(history.getValue()).hasSize(2);
        mvc.perform(get("/api/assistant/sessions/{id}", sessionId).header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isNotFound());
        assertThat(ask(stranger, sessionId, UUID.randomUUID(), "偷看")).contains("event:error", "404");
        mvc.perform(get("/api/assistant/sessions").header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(jsonPath("$.data", hasSize(0)));
    }

    @Test
    void staysWithinTheToolBudgetAndNeverChangesThePlanItself() throws Exception {
        AuthenticatedUser reader = registerAndLogin("asst_c_" + shortId());
        seedBook(reader.id(), "一本书");
        when(planner.plan(anyString(), anyList())).thenReturn(new AssistantPlan(List.of(
                new ToolRequest(ToolName.SEARCH_NOTES, "a", null),
                new ToolRequest(ToolName.SEARCH_NOTES, "b", null),
                new ToolRequest(ToolName.CONCEPT_GRAPH, null, null),
                new ToolRequest(ToolName.READING_OVERVIEW, null, null),
                new ToolRequest(ToolName.SEARCH_PASSAGES, "c", null),
                new ToolRequest(ToolName.SEARCH_NOTES, "d", null)), true));
        when(generator.stream(anyString(), anyList(), any())).thenReturn(Flux.just("你还没有进行中的计划。"));
        when(replans.createManual(any())).thenThrow(
                new com.readingagent.common.exception.BusinessException(409, "No active reading plan"));

        String body = ask(reader, null, UUID.randomUUID(), "帮我把计划放慢一点");

        assertThat(body).contains("\"toolCalls\":4", "event:done");
        ArgumentCaptor<AssistantContext> context = ArgumentCaptor.forClass(AssistantContext.class);
        verify(generator).stream(anyString(), anyList(), context.capture());
        assertThat(context.getValue().facts()).anyMatch(fact -> fact.startsWith("无法生成阅读计划调整建议"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM reading_plans WHERE user_id = ?", Long.class, reader.id()))
                .isZero();
        assertThat(body).contains("\"actions\":[]");
    }

    @Test
    void attachesAPlanProposalForTheReaderToConfirm() throws Exception {
        AuthenticatedUser reader = registerAndLogin("asst_e_" + shortId());
        when(planner.plan(anyString(), anyList())).thenReturn(
                new AssistantPlan(List.of(new ToolRequest(ToolName.READING_OVERVIEW, null, null)), true));
        when(replans.createManual(any())).thenReturn(new com.readingagent.modules.plan.model.vo.PlanProposalVO(
                42L, UUID.randomUUID(), null, null, 1L, 1L, null, null, "把每日时长降到 20 分钟", null, null, null));
        when(generator.stream(anyString(), anyList(), any())).thenReturn(Flux.just("我起草了一份调整建议，请在下方确认。"));

        String body = ask(reader, null, UUID.randomUUID(), "最近太忙，计划放慢点");

        assertThat(body).contains("\"actions\":[{\"type\":\"PLAN_PROPOSAL\",\"proposalId\":42,\"summary\":\"把每日时长降到 20 分钟\"}]");
        ArgumentCaptor<AssistantContext> context = ArgumentCaptor.forClass(AssistantContext.class);
        verify(generator).stream(anyString(), anyList(), context.capture());
        assertThat(context.getValue().facts()).anyMatch(fact -> fact.startsWith("已生成一份阅读计划调整建议"));
        long sessionId = jdbc.queryForObject(
                "SELECT id FROM chat_sessions WHERE user_id = ? AND scope = 'LIBRARY'", Long.class, reader.id());
        mvc.perform(get("/api/assistant/sessions/{id}", sessionId).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data.messages[1].actions[0].proposalId").value(42));
    }

    @Test
    void reportsAModelFailureAndRecordsTheTurnAsFailed() throws Exception {
        AuthenticatedUser reader = registerAndLogin("asst_d_" + shortId());
        when(planner.plan(anyString(), anyList()))
                .thenThrow(new com.readingagent.common.exception.BusinessException(503, "Language model is not configured"));
        String body = ask(reader, null, UUID.randomUUID(), "你好");
        assertThat(body).contains("event:error", "Language model is not configured");
        assertThat(jdbc.queryForObject("""
                SELECT status FROM chat_messages WHERE user_id = ? AND role = 'ASSISTANT'
                """, String.class, reader.id())).isEqualTo("FAILED");
    }

    @Test
    void injectsReaderProfileAndEpisodicMemoryIntoAssistantContext() throws Exception {
        AuthenticatedUser reader = registerAndLogin("asst_mem_" + shortId());
        mvc.perform(post("/api/profile/preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "type", "TOPIC",
                                "value", "存在主义哲学",
                                "stance", "LIKE"))))
                .andExpect(status().isOk());
        jdbc.update("""
                INSERT INTO reader_memories (user_id, memory_type, content, salience, status)
                VALUES (?, 'INSIGHT', '读者认为荒诞感来自对意义的主动追问。', 0.900, 'ACTIVE')
                """, reader.id());

        when(planner.plan(anyString(), anyList())).thenReturn(new AssistantPlan(List.of(), false));
        when(generator.stream(anyString(), anyList(), any())).thenReturn(Flux.just("结合你对存在主义的关注，可以这样看。"));

        String body = ask(reader, null, UUID.randomUUID(), "存在主义和荒诞感有什么联系？");
        assertThat(body).contains("event:done");

        ArgumentCaptor<AssistantContext> context = ArgumentCaptor.forClass(AssistantContext.class);
        verify(generator).stream(anyString(), anyList(), context.capture());
        assertThat(context.getValue().profileReference()).contains("存在主义哲学");
        assertThat(context.getValue().profileGuidance()).contains("Explicit preferences override inferred");
        assertThat(context.getValue().episodicMemories())
                .anyMatch(item -> item.contains("荒诞感来自对意义的主动追问"));
    }

    @Test
    void respectsExplicitCognitiveModeAndRecordsItInAgentRunTrace() throws Exception {
        AuthenticatedUser reader = registerAndLogin("asst_mode_" + shortId());
        when(planner.plan(anyString(), anyList())).thenReturn(new AssistantPlan(List.of(), false));
        when(generator.stream(anyString(), anyList(), any())).thenReturn(Flux.just("你觉得孤独是一种被动处境还是主动选择？"));

        UUID requestId = UUID.randomUUID();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("requestId", requestId);
        payload.put("question", "聊聊孤独");
        payload.put("mode", "SOCRATIC_DIALOGUE");
        var pending = mvc.perform(post("/api/assistant/stream").param("tz", "Asia/Shanghai")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(payload)))
                .andExpect(request().asyncStarted())
                .andReturn();
        pending.getAsyncResult(10_000);
        String body = mvc.perform(asyncDispatch(pending))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        assertThat(body).contains("\"mode\":\"SOCRATIC_DIALOGUE\"", "\"modeLabel\":\"思辨追问\"", "event:done");
        ArgumentCaptor<AssistantContext> context = ArgumentCaptor.forClass(AssistantContext.class);
        verify(generator).stream(anyString(), anyList(), context.capture());
        assertThat(context.getValue().mode())
                .isEqualTo(com.readingagent.modules.assistant.model.AssistantMode.SOCRATIC_DIALOGUE);

        String savedMode = jdbc.queryForObject(
                "SELECT mode FROM agent_runs WHERE user_id = ? AND request_id = ?",
                String.class, reader.id(), requestId);
        assertThat(savedMode).isEqualTo("SOCRATIC_DIALOGUE");
    }

    @Test
    void renamesAutoTitlesAndDeletesOwnedLibrarySessionsWithUserIsolation() throws Exception {
        AuthenticatedUser reader = registerAndLogin("asst_mgmt_a_" + shortId());
        AuthenticatedUser stranger = registerAndLogin("asst_mgmt_b_" + shortId());
        when(planner.plan(anyString(), anyList())).thenReturn(new AssistantPlan(List.of(), false));
        when(generator.stream(anyString(), anyList(), any())).thenReturn(Flux.just("《西线无战事》写了战争的日常化。"));
        when(titleGenerator.generateTitle(anyString(), anyString()))
                .thenReturn(java.util.Optional.of("《西线无战事》战争日常化"));

        ask(reader, null, UUID.randomUUID(), "我最近读的书里，有哪些反复出现的主题？");
        long sessionId = jdbc.queryForObject(
                "SELECT id FROM chat_sessions WHERE user_id = ? AND scope = 'LIBRARY'", Long.class, reader.id());

        // Auto-titling fills title when absent, and never overwrites once set.
        assertThat(titleService.generateAndSaveIfAbsent(
                reader.id(), sessionId, "我最近读的书里，有哪些反复出现的主题？", "《西线无战事》写了战争的日常化。"))
                .contains("《西线无战事》战争日常化");
        mvc.perform(get("/api/assistant/sessions").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].title").value("《西线无战事》战争日常化"))
                .andExpect(jsonPath("$.data[0].preview").value("我最近读的书里，有哪些反复出现的主题？"));

        // Manual rename updates the title and validates input.
        mvc.perform(patch("/api/assistant/sessions/{id}", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "   "))))
                .andExpect(status().isBadRequest());

        mvc.perform(patch("/api/assistant/sessions/{id}", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "  西线无战事主题复盘  "))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(sessionId))
                .andExpect(jsonPath("$.data.title").value("西线无战事主题复盘"));

        mvc.perform(get("/api/assistant/sessions/{id}", sessionId).header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("西线无战事主题复盘"));

        // Subsequent auto-title attempts never overwrite manual rename.
        assertThat(titleService.generateAndSaveIfAbsent(reader.id(), sessionId, "问题", "回答")).isEmpty();
        assertThat(jdbc.queryForObject("SELECT title FROM chat_sessions WHERE id = ?", String.class, sessionId))
                .isEqualTo("西线无战事主题复盘");

        // Another user cannot rename or delete this session.
        mvc.perform(patch("/api/assistant/sessions/{id}", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(stranger))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("title", "偷改标题"))))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/assistant/sessions/{id}", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isNotFound());

        // Owner deletes the session; messages cascade and agent_runs keep history with NULL session_id.
        mvc.perform(delete("/api/assistant/sessions/{id}", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk());
        mvc.perform(delete("/api/assistant/sessions/{id}", sessionId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/assistant/sessions").header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(jsonPath("$.data", hasSize(0)));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM chat_messages WHERE session_id = ?", Long.class, sessionId))
                .isZero();
    }

    private String ask(AuthenticatedUser user, Long sessionId, UUID requestId, String question) throws Exception {
        java.util.Map<String, Object> payload = new java.util.HashMap<>();
        payload.put("requestId", requestId);
        payload.put("question", question);
        if (sessionId != null) payload.put("sessionId", sessionId);
        var pending = mvc.perform(post("/api/assistant/stream").param("tz", "Asia/Shanghai")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .accept(MediaType.TEXT_EVENT_STREAM)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(payload)))
                .andExpect(request().asyncStarted())
                .andReturn();
        pending.getAsyncResult(10_000);
        return mvc.perform(asyncDispatch(pending)).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static String bearer(AuthenticatedUser user) {
        return "Bearer " + user.token();
    }

    private Long seedBook(Long userId, String title) throws Exception {
        return jdbc.queryForObject("""
                INSERT INTO books (
                    user_id, title, original_filename, object_key, file_hash,
                    file_size, content_type, reading_status
                ) VALUES (?, ?, ?, ?, ?, 1024, 'application/epub+zip', 'UNREAD')
                RETURNING id
                """,
                Long.class, userId, title, title + ".epub",
                "books/" + userId + "/" + UUID.randomUUID() + ".epub",
                sha256(userId + ":" + title));
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private String sha256(String value) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
