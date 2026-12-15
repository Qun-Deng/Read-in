package com.readingagent.modules.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import com.readingagent.modules.memory.repository.ReaderMemoryRepository;
import com.readingagent.modules.memory.service.MemoryConsolidator;
import com.readingagent.modules.memory.service.MemoryConsolidator.ExtractedMemory;
import com.readingagent.modules.memory.service.MemoryConsolidator.MemoryOperation;
import com.readingagent.modules.memory.service.MemoryConsolidator.ResolutionDecision;
import com.readingagent.modules.memory.service.MemoryService;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Integration verification for Phase 3.1:
 * - Editable, versioned {@code MEMORY.md} brief API preserving user explicit preferences on refresh
 * - Mem0 4-state temporal resolution (ADD / UPDATE with non-destructive valid_until + superseded_by / DELETE / NOOP)
 * - Pre-Compaction Flush rescuing insights before rolling summary compression
 * - Book-weighted episodic memory recall
 */
@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class MemoryBriefAndMem0IntegrationTest {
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
    @Autowired com.readingagent.modules.memory.service.ReaderMemoryBriefService briefs;

    @Test
    void readerDecisionsSurviveConsolidationAndDoNotRewriteManualBriefs() throws Exception {
        var owner = registerAndLogin("controls_" + shortId());
        var other = registerAndLogin("foreign_" + shortId());
        String auth = "Bearer " + owner.token();
        long session = jdbc.queryForObject("INSERT INTO chat_sessions(user_id,scope) VALUES (?,'LIBRARY') RETURNING id",
                Long.class, owner.id());
        jdbc.update("""
                INSERT INTO chat_messages(user_id,session_id,request_id,role,content,status)
                VALUES (?,?,?,'USER','原会话','COMPLETED')
                """, owner.id(), session, UUID.randomUUID());
        String text = "关注回忆与真实";
        long id = memoryRepository.insert(owner.id(), MemoryType.INSIGHT, text, session, List.of(), null, 0.8);
        String path = "/api/memories/" + id;
        assertThat(briefs.refreshForUser(owner.id()).contentMd()).contains(text);
        mvc.perform(get(path + "/sources").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(jsonPath("$.data.messages[0].content").value("原会话"));
        mvc.perform(get(path + "/sources").header(HttpHeaders.AUTHORIZATION, "Bearer " + other.token()))
                .andExpect(status().isNotFound());
        mvc.perform(put(path + "/enabled?value=false").header(HttpHeaders.AUTHORIZATION, "Bearer " + other.token()))
                .andExpect(status().isNotFound());
        mvc.perform(put(path + "/enabled?value=false").header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk());
        assertThat(memoryRepository.recall(owner.id(), text, null, 5)).isEmpty();
        assertThat(briefs.getOrCreate(owner.id()).contentMd()).doesNotContain(text);
        assertThat(memoryService.applyMem0Resolution(owner.id(), session, List.of(),
                new ExtractedMemory(MemoryType.INSIGHT, text, 0.9))).isFalse();
        mvc.perform(get("/api/memories?includeDisabled=true").header(HttpHeaders.AUTHORIZATION, auth))
                .andExpect(jsonPath("$.data[0].disabled").value(true));
        mvc.perform(put(path + "/enabled?value=true").header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk());
        assertThat(memoryRepository.recall(owner.id(), text, null, 5)).hasSize(1);
        mvc.perform(put("/api/memory/brief").header(HttpHeaders.AUTHORIZATION, auth)
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(Map.of("contentMd","自由格式手写简报"))))
                .andExpect(status().isOk());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete(path)
                .header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isOk());
        assertThat(briefs.refreshForUser(owner.id()).contentMd()).isEqualTo("自由格式手写简报");
        assertThat(memoryRepository.insert(owner.id(), MemoryType.INSIGHT, text, session, List.of(), null, 1)).isNull();
        mvc.perform(put(path + "/enabled?value=true").header(HttpHeaders.AUTHORIZATION, auth)).andExpect(status().isNotFound());
    }

    @Autowired MemoryService memoryService;
    @Autowired ReaderMemoryRepository memoryRepository;
    @MockitoBean MemoryConsolidator consolidator;
    @MockitoBean com.readingagent.modules.pipeline.embedding.EmbeddingClient embeddings;

    @Test
    void memoryBriefApiPreservesUserEditedExplicitPreferencesAcrossRefresh() throws Exception {
        AuthenticatedUser reader = registerAndLogin("brief_" + shortId());

        // Seed a READING book so compiled brief includes it in section 3
        String key = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size, reading_status)
                VALUES (?, '局外人', 'stranger.epub', ?, ?, 1024, 'READING')
                """, reader.id(), "books/" + key, key + key);

        // 1. GET auto-compiles version 1
        mvc.perform(get("/api/memory/brief")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.tokenCount").isNumber())
                .andExpect(jsonPath("$.data.contentMd").value(org.hamcrest.Matchers.containsString("《局外人》")));

        // 2. PUT user edits Section 1 explicitly -> version 2, userEditedAt set
        String customMd = """
                ## 显式偏好（最高优先级）
                - 不要剧透任何外文小说结局，优先用苏格拉底追问。

                ## 伴读风格与认知脚手架
                - 简洁直接。
                """;
        mvc.perform(put("/api/memory/brief")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("contentMd", customMd))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.userEditedAt").isNotEmpty());

        // 3. Seed an active QUESTION memory then POST /refresh -> version 3, user Section 1 preserved verbatim!
        memoryRepository.insert(reader.id(), MemoryType.QUESTION, "默尔索的冷漠究竟是反抗还是麻木？",
                null, List.of(), null, 0.85);

        String refreshedBody = mvc.perform(post("/api/memory/brief/refresh")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(3))
                .andReturn().getResponse().getContentAsString();
        String refreshedMd = json.readTree(refreshedBody).path("data").path("contentMd").asText();
        assertThat(refreshedMd).contains("不要剧透任何外文小说结局，优先用苏格拉底追问。");
        assertThat(refreshedMd).contains("《局外人》");
        assertThat(refreshedMd).contains("默尔索的冷漠究竟是反抗还是麻木？");
    }

    @Test
    void mem0FourStateEvolutionAndPreCompactionFlushWorkWithoutDestructiveLoss() throws Exception {
        AuthenticatedUser reader = registerAndLogin("mem0_" + shortId());
        long sessionId = jdbc.queryForObject("""
                INSERT INTO chat_sessions (user_id, book_id, scope)
                VALUES (?, NULL, 'LIBRARY') RETURNING id
                """, Long.class, reader.id());

        // Seed initial memory
        Long oldId = memoryRepository.insert(
                reader.id(), MemoryType.INSIGHT, "读者初步认为默尔索只是情绪冷漠。", sessionId, List.of(10L), null, 0.7);
        assertThat(oldId).isNotNull();

        // 1. NOOP prevents duplicate insertion
        when(consolidator.resolveOperation(any(), anyList()))
                .thenReturn(new ResolutionDecision(MemoryOperation.NOOP, oldId, "重复", 0.7));
        boolean noopAdded = memoryService.applyMem0Resolution(
                reader.id(), sessionId, List.of(10L),
                new ExtractedMemory(MemoryType.INSIGHT, "读者初步认为默尔索只是情绪冷漠。", 0.7));
        assertThat(noopAdded).isFalse();
        assertThat(memoryRepository.listActive(reader.id(), 10)).hasSize(1);

        // 2. UPDATE creates new row and non-destructively supersedes old row (valid_until + superseded_by)
        when(consolidator.resolveOperation(any(), anyList()))
                .thenReturn(new ResolutionDecision(
                        MemoryOperation.UPDATE, oldId,
                        "读者进一步认为默尔索的冷漠本质上是对虚伪社会表演的拒绝。", 0.9));
        boolean updated = memoryService.applyMem0Resolution(
                reader.id(), sessionId, List.of(10L),
                new ExtractedMemory(MemoryType.INSIGHT, "默尔索拒绝虚伪表演", 0.9));
        assertThat(updated).isTrue();

        List<ReaderMemoryVO> active = memoryRepository.listActive(reader.id(), 10);
        assertThat(active).hasSize(1);
        Long newId = active.getFirst().id();
        assertThat(newId).isNotEqualTo(oldId);
        assertThat(active.getFirst().content()).contains("拒绝");

        Map<String, Object> oldRow = jdbc.queryForMap(
                "SELECT status, valid_until, superseded_by FROM reader_memories WHERE id = ?", oldId);
        assertThat(oldRow.get("status")).isEqualTo("ACTIVE");
        assertThat(oldRow.get("valid_until")).isNotNull();
        assertThat(oldRow.get("superseded_by")).isEqualTo(newId);

        // 3. Pre-Compaction Flush rescues insight from overflowing turns before rolling_summary truncation
        for (int i = 1; i <= 4; i++) {
            UUID req = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO chat_messages (session_id, user_id, request_id, role, content, status)
                    VALUES (?, ?, ?, 'USER', ?, 'COMPLETED')
                    """, sessionId, reader.id(), req, "长对话问题 " + i);
            jdbc.update("""
                    INSERT INTO chat_messages (session_id, user_id, request_id, role, content, status)
                    VALUES (?, ?, ?, 'ASSISTANT', ?, 'COMPLETED')
                    """, sessionId, reader.id(), req, "长对话回答 " + i);
        }
        when(consolidator.flushBeforeCompaction(anyList(), anyList()))
                .thenReturn(List.of(new ExtractedMemory(
                        MemoryType.CROSS_BOOK_LINK, "读者将《局外人》与《审判》的荒诞程序并置思考。", 0.88)));
        when(consolidator.summarizeConversation(nullable(String.class), anyList()))
                .thenReturn(Optional.of("已压缩的早期对话摘要"));
        when(consolidator.extractEpisodicMemory(anyString(), anyString(), anyList()))
                .thenReturn(Optional.empty());
        when(consolidator.resolveOperation(any(), anyList()))
                .thenReturn(new ResolutionDecision(
                        MemoryOperation.ADD, null, "读者将《局外人》与《审判》的荒诞程序并置思考。", 0.88));

        memoryService.consolidateNow(reader.id(), sessionId, 6, "q", "a", List.of(10L), List.of("局外人"));

        List<ReaderMemoryVO> afterFlush = memoryRepository.listActive(reader.id(), 10);
        assertThat(afterFlush).extracting(ReaderMemoryVO::content)
                .anyMatch(c -> c.contains("《审判》"));

        // 4. Book-weighted recall prioritizes same-book memory
        memoryRepository.insert(reader.id(), MemoryType.INSIGHT, "关于荒诞与司法程序的通用感悟",
                sessionId, List.of(999L), null, 0.8);
        var bookRecalled = memoryRepository.recall(reader.id(), "荒诞 程序", null, 10L, 2);
        assertThat(bookRecalled).isNotEmpty();
        assertThat(bookRecalled.getFirst().bookIds()).contains(10L);
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of("username", username, "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
