package com.readingagent.modules.graph;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.graph.community.CommunitySummarizer.CommunitySummary;
import com.readingagent.modules.graph.community.GraphCommunityService;
import com.readingagent.modules.graph.GraphWork;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class GraphCommunityIntegrationTest {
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
    @Autowired GraphWork work;
    @Autowired ConceptGraphTool conceptGraphTool;

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void staleCommunityDraftLeavesLastCommittedSummaryIntact() throws Exception {
        long user = registerAndLogin("stale_" + shortId()).id();
        long book = seedBook(user, "Book");
        long note = seedNote(user, book, "quote", "initial");
        long source = seedSource(user, book, note);
        seedMention(user, source, seedConcept(user, "first"));
        seedMention(user, source, seedConcept(user, "second"));
        UserContext.setUserId(user);
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var service = new GraphCommunityService(new NamedParameterJdbcTemplate(jdbc), work, input -> {
            assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
            if (calls.incrementAndGet() == 1) return new CommunitySummary("first", "committed");
            jdbc.update("UPDATE reading_notes SET content='changed again' WHERE id=?", note);
            return new CommunitySummary("second", "obsolete");
        }, 1.0, java.util.Optional.empty());
        var original = service.rebuildForUser(user).getFirst();
        jdbc.update("UPDATE reading_notes SET content='edited' WHERE id=?", note);
        var persisted = service.rebuildForUser(user).getFirst();
        assertThat(calls.get()).isEqualTo(2);
        assertThat(persisted.id()).isEqualTo(original.id());
        assertThat(persisted.summary()).isEqualTo("committed");
    }

    @Test
    void detectsTwoCrossBookCommunitiesCachesByFingerprintAndPowersGlobalAndTwoHopGraphRag() throws Exception {
        AuthenticatedUser reader = registerAndLogin("comm_a_" + shortId());
        AuthenticatedUser stranger = registerAndLogin("comm_b_" + shortId());

        // Cluster A: Existentialism across 2 books.
        long strangerBook = seedBook(reader.id(), "局外人");
        long sisyphusBook = seedBook(reader.id(), "西西弗神话");
        long noteA1 = seedNote(reader.id(), strangerBook, "今天妈妈死了", "默尔索的冷漠与存在孤独");
        long noteA2 = seedNote(reader.id(), sisyphusBook, "推石上山本身足以充实人心", "直面荒诞后的清醒反抗");

        long cLonely = seedConcept(reader.id(), "孤独");
        long cAbsurd = seedConcept(reader.id(), "荒诞");
        long cRevolt = seedConcept(reader.id(), "反抗");
        long srcA1 = seedSource(reader.id(), strangerBook, noteA1);
        long srcA2 = seedSource(reader.id(), sisyphusBook, noteA2);
        seedMention(reader.id(), srcA1, cLonely);
        seedMention(reader.id(), srcA1, cAbsurd);
        seedMention(reader.id(), srcA2, cAbsurd);
        seedMention(reader.id(), srcA2, cRevolt);
        seedNoteLink(reader.id(), noteA1, strangerBook, noteA2, sisyphusBook,
                "CONTRAST", "默尔索的被动疏离与西西弗的清醒反抗形成张力");

        // Cluster B: Cosmic civilization across 2 books.
        long threeBody = seedBook(reader.id(), "三体");
        long foundation = seedBook(reader.id(), "基地");
        long noteB1 = seedNote(reader.id(), threeBody, "宇宙就是一座黑暗森林", "黑暗森林与宇宙社会学公理");
        long noteB2 = seedNote(reader.id(), foundation, "心理史学预测银河帝国的衰落", "大尺度文明演化的数学规律");

        long cDarkForest = seedConcept(reader.id(), "黑暗森林");
        long cCosmicSoc = seedConcept(reader.id(), "宇宙社会学");
        long cPsychoHist = seedConcept(reader.id(), "心理史学");
        long srcB1 = seedSource(reader.id(), threeBody, noteB1);
        long srcB2 = seedSource(reader.id(), foundation, noteB2);
        seedMention(reader.id(), srcB1, cDarkForest);
        seedMention(reader.id(), srcB1, cCosmicSoc);
        seedMention(reader.id(), srcB2, cCosmicSoc);
        seedMention(reader.id(), srcB2, cPsychoHist);
        seedNoteLink(reader.id(), noteB1, threeBody, noteB2, foundation,
                "EXTENDS", "将宇宙尺度的博弈延伸为宏观文明演化规律");

        // 1. Rebuild communities via API.
        String rebuildBody = mvc.perform(post("/api/graph/communities/rebuild")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(2)))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);

        JsonNode communities = json.readTree(rebuildBody).path("data");
        assertThat(communities.get(0).path("modularityScore").asDouble()).isGreaterThan(0.2);
        List<String> summaries = List.of(
                communities.get(0).path("summary").asText(),
                communities.get(1).path("summary").asText());
        assertThat(summaries).anyMatch(s -> s.contains("局外人") && s.contains("西西弗神话"));
        assertThat(summaries).anyMatch(s -> s.contains("三体") && s.contains("基地"));

        // 2. GET /api/graph returns communities and annotates every CONCEPT node with communityId.
        String graphBody = mvc.perform(get("/api/graph")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.communities", hasSize(2)))
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        JsonNode graphNodes = json.readTree(graphBody).path("data").path("nodes");
        for (JsonNode node : graphNodes) {
            if ("CONCEPT".equals(node.path("type").asText())) {
                assertThat(node.path("communityId").isNumber()).isTrue();
            }
        }

        // 3. Cross-tenant isolation: stranger sees 0 communities.
        mvc.perform(get("/api/graph/communities")
                        .header(HttpHeaders.AUTHORIZATION, bearer(stranger)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasSize(0)));

        // 4. Fingerprint caching: custom summary survives unchanged rebuild.
        long firstCommunityId = communities.get(0).path("id").asLong();
        jdbc.update("UPDATE knowledge_communities SET summary = '缓存的思想总结' WHERE id = ? AND user_id = ?",
                firstCommunityId, reader.id());
        String rebuiltAgain = mvc.perform(post("/api/graph/communities/rebuild")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(rebuiltAgain).contains("缓存的思想总结");

        // 5. ConceptGraphTool: Global GraphRAG returns community themes; 2-hop Local returns sibling concepts & evidence.
        UserContext.setUserId(reader.id());
        ToolResult globalResult = conceptGraphTool.execute(new ConceptGraphTool.Input(""));
        assertThat(globalResult.facts())
                .anyMatch(fact -> fact.startsWith("思想主题簇「") && fact.contains("孤独"))
                .anyMatch(fact -> fact.startsWith("思想主题簇「") && fact.contains("黑暗森林"));

        ToolResult localResult = conceptGraphTool.execute(new ConceptGraphTool.Input("孤独"));
        assertThat(localResult.facts())
                .anyMatch(fact -> fact.startsWith("所属思想主题簇「") && fact.contains("反抗"))
                .anyMatch(fact -> fact.startsWith("二跳关联概念：") && fact.contains("反抗"));
        assertThat(localResult.evidence())
                .extracting(EvidenceItem::noteId)
                .contains(noteA1, noteA2);
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk());
        String loginBody = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode data = json.readTree(loginBody).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private long seedBook(long userId, String title) throws Exception {
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((userId + ":" + title + ":" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8)));
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024)
                RETURNING id
                """, Long.class, userId, title, title + ".epub", "books/" + userId + "/" + hash + ".epub", hash);
    }

    private long seedNote(long userId, long bookId, String quote, String content) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, content, color, chapter_title)
                VALUES (?, ?, ?, ?, ?, 'YELLOW', '第一章')
                RETURNING id
                """, Long.class, userId, bookId, "epubcfi(/6/" + UUID.randomUUID().hashCode() + ")", quote, content);
    }

    private long seedConcept(long userId, String name) {
        return jdbc.queryForObject("""
                INSERT INTO knowledge_concepts (user_id, name, normalized_name)
                VALUES (?, ?, ?)
                RETURNING id
                """, Long.class, userId, name, name.toLowerCase());
    }

    private long seedSource(long userId, long bookId, long noteId) {
        return jdbc.queryForObject("""
                INSERT INTO knowledge_sources (user_id, book_id, source_type, note_id, indexed_at)
                VALUES (?, ?, 'NOTE', ?, CURRENT_TIMESTAMP)
                RETURNING id
                """, Long.class, userId, bookId, noteId);
    }

    private void seedMention(long userId, long sourceId, long conceptId) {
        jdbc.update("INSERT INTO knowledge_mentions (source_id, concept_id, user_id) VALUES (?, ?, ?)",
                sourceId, conceptId, userId);
    }

    private void seedNoteLink(
            long userId, long srcNote, long srcBook, long tgtNote, long tgtBook,
            String relation, String explanation) throws Exception {
        String dedup = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest((srcNote + ":" + tgtNote + ":" + UUID.randomUUID()).getBytes(StandardCharsets.UTF_8)));
        jdbc.update("""
                INSERT INTO knowledge_links (
                    user_id, source_note_id, source_book_id, target_type, target_note_id, target_book_id,
                    relation_type, explanation, confidence, origin, dedup_key)
                VALUES (?, ?, ?, 'NOTE', ?, ?, ?, ?, 0.900, 'AUTO', ?)
                """, userId, srcNote, srcBook, tgtNote, tgtBook, relation, explanation, dedup);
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
