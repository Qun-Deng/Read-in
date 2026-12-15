package com.readingagent.modules.memory;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.service.MemoryConsolidator;
import com.readingagent.modules.memory.service.MemoryConsolidator.ExtractedMemory;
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

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class MemoryIntegrationTest {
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
    @Autowired MemoryService memoryService;
    @MockitoBean MemoryConsolidator consolidator;
    @MockitoBean com.readingagent.modules.pipeline.embedding.EmbeddingClient embeddings;

    @Test
    void consolidatesRollingSummaryAndEpisodicMemoryWithUserIsolationAndForget() throws Exception {
        AuthenticatedUser reader = registerAndLogin("mem_a_" + shortId());
        AuthenticatedUser stranger = registerAndLogin("mem_b_" + shortId());
        long sessionId = jdbc.queryForObject("""
                INSERT INTO chat_sessions (user_id, book_id, scope)
                VALUES (?, NULL, 'LIBRARY') RETURNING id
                """, Long.class, reader.id());
        for (int i = 1; i <= 4; i++) {
            UUID req = UUID.randomUUID();
            jdbc.update("""
                    INSERT INTO chat_messages (session_id, user_id, request_id, role, content, status)
                    VALUES (?, ?, ?, 'USER', ?, 'COMPLETED')
                    """, sessionId, reader.id(), req, "问题 " + i);
            jdbc.update("""
                    INSERT INTO chat_messages (session_id, user_id, request_id, role, content, status)
                    VALUES (?, ?, ?, 'ASSISTANT', ?, 'COMPLETED')
                    """, sessionId, reader.id(), req, "回答 " + i);
        }

        when(consolidator.summarizeConversation(nullable(String.class), anyList()))
                .thenReturn(Optional.of("读者此前重点讨论了《局外人》中的司法荒诞感。"));
        when(consolidator.extractEpisodicMemory(anyString(), anyString(), anyList()))
                .thenReturn(Optional.of(new ExtractedMemory(
                        MemoryType.CROSS_BOOK_LINK,
                        "读者将《局外人》的庭审荒诞与《西线无战事》的秩序麻木联系在一起。",
                        0.85)));

        memoryService.consolidateNow(
                reader.id(),
                sessionId,
                6,
                "这两本书对荒诞和麻木有什么共鸣？",
                "它们都揭示了体制对个体情感的剥离。",
                List.of(),
                List.of("局外人", "西线无战事"));

        MemoryService.MemorySnapshot loaded = memoryService.loadForTurn(
                reader.id(), sessionId, "局外人 庭审 荒诞");
        assertThat(loaded.rollingSummary()).contains("司法荒诞感");
        assertThat(loaded.episodicMemories()).singleElement()
                .satisfies(item -> assertThat(item).contains("CROSS_BOOK_LINK", "秩序麻木"));

        var listResponse = mvc.perform(get("/api/memories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].type").value("CROSS_BOOK_LINK"))
                .andReturn();
        long memoryId = json.readTree(listResponse.getResponse().getContentAsByteArray())
                .path("data").get(0).path("id").asLong();

        mvc.perform(get("/api/memories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + stranger.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));
        mvc.perform(delete("/api/memories/{id}", memoryId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + stranger.token()))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/memories/{id}", memoryId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token()))
                .andExpect(status().isOk());
        mvc.perform(get("/api/memories")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + reader.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        MemoryService.MemorySnapshot afterForget = memoryService.loadForTurn(
                reader.id(), sessionId, "局外人 庭审 荒诞");
        assertThat(afterForget.episodicMemories()).isEmpty();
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

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
