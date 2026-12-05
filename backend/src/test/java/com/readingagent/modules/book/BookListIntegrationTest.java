package com.readingagent.modules.book;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class BookListIntegrationTest {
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

    @Test
    void listsOnlyCurrentUserBooksWithPaginationFiltersAndStableOrder() throws Exception {
        AuthenticatedUser userA = registerAndLogin("reader_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("reader_b_" + shortId());
        seedBook(userA, "Alpha Book", "UNREAD", "2026-12-01T10:00:00Z");
        seedBook(userA, "The Little Prince", "READING", "2026-12-02T10:00:00Z");
        seedBook(userA, "Zeta Book", "FINISHED", "2026-12-03T10:00:00Z");
        seedBook(userB, "User B Secret", "UNREAD", "2026-12-04T10:00:00Z");

        var firstPage = mvc.perform(get("/api/books")
                        .param("page", "1")
                        .param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.page").value(1))
                .andExpect(jsonPath("$.data.size").value(2))
                .andExpect(jsonPath("$.data.total").value(3))
                .andExpect(jsonPath("$.data.pages").value(2))
                .andExpect(jsonPath("$.data.records.length()").value(2))
                .andExpect(jsonPath("$.data.records[0].title").value("Zeta Book"))
                .andExpect(jsonPath("$.data.records[1].title").value("The Little Prince"))
                .andExpect(jsonPath("$.data.records[0].objectKey").doesNotExist())
                .andExpect(jsonPath("$.data.records[0].fileHash").doesNotExist())
                .andReturn();
        assertThat(firstPage.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .doesNotContain("User B Secret");

        mvc.perform(get("/api/books")
                        .param("page", "2")
                        .param("size", "2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records.length()").value(1))
                .andExpect(jsonPath("$.data.records[0].title").value("Alpha Book"));

        mvc.perform(get("/api/books")
                        .param("status", "READING")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].status").value("READING"));

        mvc.perform(get("/api/books")
                        .param("keyword", "little")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].title").value("The Little Prince"));
    }

    @Test
    void validatesListParametersAndAuthentication() throws Exception {
        AuthenticatedUser user = registerAndLogin("query_" + shortId());

        mvc.perform(get("/api/books"))
                .andExpect(status().isUnauthorized());
        mvc.perform(get("/api/books").param("page", "0")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/books").param("size", "101")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/books").param("status", "BROKEN")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/books").param("keyword", "x".repeat(101))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/api/books").param("page", "not-a-number")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    private void seedBook(AuthenticatedUser user, String title, String status,
                          String createdAt) throws Exception {
        OffsetDateTime timestamp = OffsetDateTime.parse(createdAt);
        jdbc.update("""
                INSERT INTO books (
                    user_id, title, original_filename, object_key, file_hash,
                    file_size, content_type, reading_status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, ?, 'application/epub+zip', ?, ?, ?)
                """,
                user.id(), title, title + ".epub",
                "books/" + user.id() + "/" + UUID.randomUUID() + ".epub",
                sha256(user.id() + ":" + title), 1024L, status, timestamp, timestamp);
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType("application/json").content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login").contentType("application/json").content(body))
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
