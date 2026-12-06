package com.readingagent.modules.profile;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceBundle;
import com.readingagent.modules.profile.inference.InferredFacetDraft;
import com.readingagent.modules.profile.inference.ProfileFacetInference;
import com.readingagent.modules.profile.model.ProfileFacetType;
import com.readingagent.modules.profile.model.ProfileStance;
import io.jsonwebtoken.Jwts;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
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
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "profile.inference.refresh-lock-ms=5000")
@AutoConfigureMockMvc
@Testcontainers
class ReaderProfileRefreshIntegrationTest {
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
    @MockitoBean ProfileFacetInference inference;

    @Test
    void refreshValidatesEvidenceHonorsExplicitPreferencesAndReusesRequest() throws Exception {
        AuthenticatedUser userA = registerAndLogin("pr_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("pr_b_" + shortId());
        Long book = seedBook(userA.id(), "时间与记忆");
        Long session = seedSession(userA.id(), book, 1_800, "2026-12-06T21:15:00");
        Long note = seedNote(userA.id(), book, "时间不是刻度。", "记忆塑造了时间感。");
        createPreference(userA, "TOPIC", "社科", "DISLIKE");

        InferredFacetDraft valid = new InferredFacetDraft(
                ProfileFacetType.READING_WINDOW,
                "21:00-23:00",
                ProfileStance.NEUTRAL,
                new BigDecimal("0.82"),
                "你最近更常在晚间集中阅读。",
                List.of("S:" + session, "B:" + book));
        InferredFacetDraft topic = new InferredFacetDraft(
                ProfileFacetType.TOPIC,
                "时间与记忆",
                ProfileStance.LIKE,
                new BigDecimal("0.74"),
                "你的笔记反复出现时间与记忆的联系。",
                List.of("N:" + note));
        InferredFacetDraft conflict = new InferredFacetDraft(
                ProfileFacetType.TOPIC,
                "社科",
                ProfileStance.LIKE,
                new BigDecimal("0.90"),
                "模型试图覆盖显式偏好。",
                List.of("N:" + note));
        InferredFacetDraft forged = new InferredFacetDraft(
                ProfileFacetType.ENGAGEMENT,
                "长阅读会话",
                ProfileStance.NEUTRAL,
                new BigDecimal("0.88"),
                "伪造证据不应落库。",
                List.of("S:999999"));
        when(inference.infer(anyList(), any(ProfileEvidenceBundle.class)))
                .thenReturn(List.of(valid, topic, conflict, forged));
        UUID requestId = UUID.randomUUID();

        var first = mvc.perform(post("/api/profile/refresh")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refresh(requestId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.explicitPreferences.length()").value(1))
                .andExpect(jsonPath("$.data.inferredFacets.length()").value(2))
                .andExpect(jsonPath("$.data.inferredFacets[0].evidence.length()").isNotEmpty())
                .andExpect(jsonPath("$.data.inferredFacets[0].origin").value("INFERRED"))
                .andReturn();
        var body = json.readTree(first.getResponse().getContentAsByteArray()).path("data");
        assertThat(body.path("inferredFacets").toString())
                .doesNotContain("模型试图覆盖显式偏好", "伪造证据不应落库");

        mvc.perform(post("/api/profile/refresh")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refresh(requestId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.inferredFacets.length()").value(2));
        verify(inference, times(1)).infer(anyList(), any(ProfileEvidenceBundle.class));

        mvc.perform(post("/api/profile/refresh")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refresh(requestId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.inferredFacets").isEmpty());
        mvc.perform(get("/api/profile")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userB)))
                .andExpect(jsonPath("$.data.explicitPreferences").isEmpty());
        mvc.perform(get("/api/profile/advice")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profileVersion").value(2))
                .andExpect(jsonPath("$.data.includedFacets.length()").value(3))
                .andExpect(jsonPath("$.data.truncated").value(false));
        verify(inference, times(1)).infer(anyList(), any(ProfileEvidenceBundle.class));
    }

    @Test
    void failedRefreshReleasesClaimAndKeepsThePreviousProfile() throws Exception {
        AuthenticatedUser user = registerAndLogin("pr_retry_" + shortId());
        Long book = seedBook(user.id(), "失败重试");
        Long note = seedNote(user.id(), book, "一句笔记", "一段想法");
        UUID requestId = UUID.randomUUID();
        when(inference.infer(anyList(), any(ProfileEvidenceBundle.class)))
                .thenThrow(new BusinessException(502, "model failed"))
                .thenReturn(List.of(new InferredFacetDraft(
                        ProfileFacetType.TOPIC,
                        "失败重试",
                        ProfileStance.LIKE,
                        new BigDecimal("0.70"),
                        "重试后恢复。",
                        List.of("N:" + note))));

        mvc.perform(post("/api/profile/refresh")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refresh(requestId)))
                .andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.message").value("model failed"));
        mvc.perform(get("/api/profile")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.inferredFacets").isEmpty());

        mvc.perform(post("/api/profile/refresh")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(refresh(requestId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.inferredFacets[0].value").value("失败重试"));
        verify(inference, times(2)).infer(anyList(), any(ProfileEvidenceBundle.class));
    }

    @Test
    void concurrentRefreshesRunTheModelOnceAndTheSecondRequestGetsAConflict() throws Exception {
        AuthenticatedUser user = registerAndLogin("pr_conc_" + shortId());
        Long book = seedBook(user.id(), "并发刷新");
        Long note = seedNote(user.id(), book, "并发笔记", "并发想法");
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        when(inference.infer(anyList(), any(ProfileEvidenceBundle.class))).thenAnswer(invocation -> {
            started.countDown();
            if (!release.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("test release timeout");
            }
            return List.of(new InferredFacetDraft(
                    ProfileFacetType.TOPIC,
                    "并发主题",
                    ProfileStance.LIKE,
                    new BigDecimal("0.75"),
                    "并发刷新只执行一次。",
                    List.of("N:" + note)));
        });
        UUID requestId = UUID.randomUUID();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> mvc.perform(post("/api/profile/refresh")
                            .header(HttpHeaders.AUTHORIZATION, bearer(user))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(refresh(requestId)))
                    .andReturn());
            try {
                assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
                mvc.perform(post("/api/profile/refresh")
                                .header(HttpHeaders.AUTHORIZATION, bearer(user))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(refresh(UUID.randomUUID())))
                        .andExpect(status().isConflict());
            } finally {
                release.countDown();
            }
            assertThat(first.get().getResponse().getStatus()).isEqualTo(200);
        }
        verify(inference, times(1)).infer(anyList(), any(ProfileEvidenceBundle.class));
    }

    private void createPreference(
            AuthenticatedUser user, String type, String value, String stance) throws Exception {
        mvc.perform(post("/api/profile/preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "type", type, "value", value, "stance", stance))))
                .andExpect(status().isOk());
    }

    private String refresh(UUID requestId) throws Exception {
        return json.writeValueAsString(Map.of("requestId", requestId, "userId", -1));
    }

    private String bearer(AuthenticatedUser user) {
        return "Bearer " + user.token();
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private Long seedBook(Long userId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, 1024)
                RETURNING id
                """, Long.class, userId, title, title + ".epub",
                "books/" + userId + "/" + key, key + key);
    }

    private Long seedSession(Long userId, Long bookId, int seconds, String localStart) {
        LocalDateTime local = LocalDateTime.parse(localStart);
        OffsetDateTime startedAt = local.atOffset(ZoneOffset.ofHours(8));
        return jdbc.queryForObject("""
                INSERT INTO reading_sessions (
                    user_id, book_id, client_session_id, started_at, read_date,
                    local_started_at, duration_seconds
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                RETURNING id
                """, Long.class, userId, bookId, UUID.randomUUID(), startedAt,
                local.toLocalDate(), local, seconds);
    }

    private Long seedNote(Long userId, Long bookId, String quote, String content) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (
                    user_id, book_id, cfi, quote, chapter_title, content, color
                ) VALUES (?, ?, 'epubcfi(/6/4)', ?, '时间', ?, 'BLUE')
                RETURNING id
                """, Long.class, userId, bookId, quote, content);
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
