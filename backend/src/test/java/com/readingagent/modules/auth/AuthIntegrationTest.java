package com.readingagent.modules.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.common.util.JwtUtil;
import com.readingagent.modules.auth.model.dto.RegisterRequest;
import com.readingagent.modules.auth.service.AuthService;
import io.jsonwebtoken.Jwts;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = "jwt.expiration=3600")
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class AuthIntegrationTest {
    private static final SecretKey KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(KEY.getEncoded()));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired JwtUtil jwtUtil;
    @Autowired AuthService authService;

    @AfterEach
    void contextIsCleared() {
        try {
            assertThat(UserContext.getUserId()).isNull();
        } finally {
            UserContext.clear();
        }
    }

    @Test
    void registersWithBcryptAndRejectsDuplicateUsername() throws Exception {
        register("reader");
        String hash = jdbc.queryForObject("SELECT password_hash FROM users WHERE username = ?", String.class, "reader");
        assertThat(hash).startsWith("$2a$10$").isNotEqualTo("password123");
        assertThat(new BCryptPasswordEncoder().matches("password123", hash)).isTrue();
        assertThat(jdbc.queryForObject("SELECT created_at IS NOT NULL AND updated_at IS NOT NULL FROM users WHERE username = ?", Boolean.class, "reader")).isTrue();
        postJson("/api/auth/register", Map.of("username", "reader", "password", "password123"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value("Username already exists"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE username = ?", Long.class, "reader")).isEqualTo(1L);
    }

    @Test
    void logsInAndUsesSameErrorForUnknownUserAndWrongPassword() throws Exception {
        register("reader");
        JsonNode data = login("reader");
        String token = data.get("token").asText();
        assertThat(token).startsWith("eyJ");
        assertThat(jwtUtil.parseToken(token).get("username", String.class)).isEqualTo("reader");
        assertThat(jwtUtil.parseToken(token).get("userId", Long.class)).isEqualTo(data.get("userId").asLong());
        String expected = "\u7528\u6237\u540d\u6216\u5bc6\u7801\u9519\u8bef";
        for (String username : new String[]{"reader", "unknown_user"}) {
            postJson("/api/auth/login", Map.of("username", username, "password", "wrongpass"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(400))
                    .andExpect(jsonPath("$.message").value(expected));
        }
    }

    @Test
    void renewalRequiresAnActiveLoginAndPreservesItsStart() throws Exception {
        mvc.perform(post("/api/auth/renew")).andExpect(status().isUnauthorized());
        register("renew_reader");
        String token = login("renew_reader").path("token").asText();
        var claims = jwtUtil.parseToken(token);
        long start = claims.get("sessionStart", Long.class);
        var nearExpiry = Jwts.claims().add(claims).expiration(Date.from(Instant.now().plusSeconds(30))).build();
        var renewed = jwtUtil.parseToken(jwtUtil.renew(nearExpiry));
        assertThat(renewed.get("sessionStart", Long.class)).isEqualTo(start);
        assertThat(renewed.getExpiration()).isAfter(nearExpiry.getExpiration());
        assertThat(jwtUtil.renew(Jwts.claims().add(claims).add("sessionStart", start - 28800).build())).isNull();
        assertThat(renewed.getExpiration().toInstant().getEpochSecond()).isLessThanOrEqualTo(start + 28800);
        mvc.perform(post("/api/auth/renew").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void returnsOnlyAuthenticatedUserAndNoPasswordFields() throws Exception {
        register("reader");
        register("another_reader");
        JsonNode data = login("reader");
        Long otherId = jdbc.queryForObject("SELECT id FROM users WHERE username = 'another_reader'", Long.class);
        mvc.perform(get("/api/auth/me").param("userId", otherId.toString())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + data.get("token").asText()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.userId").value(data.get("userId").asLong()))
                .andExpect(jsonPath("$.data.username").value("reader"))
                .andExpect(jsonPath("$.data.nickname").value("Reader"))
                .andExpect(jsonPath("$.data.passwordHash").doesNotExist())
                .andExpect(jsonPath("$.data.password_hash").doesNotExist())
                .andExpect(jsonPath("$.data.password").doesNotExist());
        mvc.perform(get("/api/auth/me")).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsMissingTokenAndClearsStaleContext() throws Exception {
        UserContext.setUserId(123L);
        mvc.perform(get("/api/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string(HttpHeaders.WWW_AUTHENTICATE, "Bearer"))
                .andExpect(jsonPath("$.code").value(401));
        assertThat(UserContext.getUserId()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"Bearer forged.token.value", "Basic abc", "Bearer ", "Bearer", "Bearer null"})
    void rejectsInvalidAuthorizationHeaders(String header) throws Exception {
        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, header))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(401));
    }

    @Test
    void rejectsWrongSignatureExpiredAndUnsignedTokens() throws Exception {
        Instant now = Instant.now();
        String forged = Jwts.builder().claim("userId", 1L).claim("username", "reader")
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(3600)))
                .signWith(Jwts.SIG.HS256.key().build()).compact();
        String expired = Jwts.builder().claim("userId", 1L).claim("username", "reader")
                .issuedAt(Date.from(now.minusSeconds(120))).expiration(Date.from(now.minusSeconds(60)))
                .signWith(KEY).compact();
        String unsigned = Jwts.builder().claim("userId", 1L).claim("username", "reader")
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(3600))).compact();
        for (String token : new String[]{forged, expired, unsigned}) {
            unauthorizedToken(token);
        }
    }

    @Test
    void rejectsSignedTokensWithoutRequiredClaims() throws Exception {
        Instant now = Instant.now();
        String noExpiry = Jwts.builder().claim("userId", 1L).claim("username", "reader")
                .issuedAt(Date.from(now)).signWith(KEY).compact();
        String noUser = Jwts.builder().claim("username", "reader")
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(3600))).signWith(KEY).compact();
        String invalidId = Jwts.builder().claim("userId", "not-a-number").claim("username", "reader")
                .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(3600))).signWith(KEY).compact();
        for (String token : new String[]{noExpiry, noUser, invalidId}) {
            unauthorizedToken(token);
        }
    }

    @Test
    void rejectsDuplicateAuthorizationHeaders() throws Exception {
        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer first", "Bearer second"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void clearsContextAfterUserLookupFailure() throws Exception {
        register("reader");
        String token = login("reader").get("token").asText();
        jdbc.update("DELETE FROM users WHERE username = ?", "reader");
        unauthorizedToken(token);
        assertThat(UserContext.getUserId()).isNull();
    }

    @ParameterizedTest
    @CsvSource({"ab,password123", "reader,short", "abcdefghijklmnopqrstu,password123", "reader,abcdefghijklmnopqrstuvwxyz1234567"})
    void rejectsInvalidRegistrationLengths(String username, String password) throws Exception {
        postJson("/api/auth/register", Map.of("username", username, "password", password))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void rejectsBlankFieldsLongNicknameAndOversizedBcryptInput() throws Exception {
        postJson("/api/auth/register", Map.of("username", "   ", "password", "      "))
                .andExpect(status().isBadRequest());
        postJson("/api/auth/register", Map.of("username", "reader", "password", "password123", "nickname", "x".repeat(51)))
                .andExpect(status().isBadRequest());
        postJson("/api/auth/register", Map.of("username", "reader", "password", "\u5bc6".repeat(25)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void acceptsOptionalNicknameAndRejectsMalformedJson() throws Exception {
        postJson("/api/auth/register", Map.of("username", "reader", "password", "password123"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT nickname FROM users WHERE username = ?", String.class, "reader")).isNull();
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content("{"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void concurrentRegistrationsCreateOnlyOneUser() throws Exception {
        String username = "concurrent_reader";
        CountDownLatch start = new CountDownLatch(1);
        var request = new RegisterRequest(username, "password123", null);
        try (var executor = Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Callable<Boolean> register = () -> {
                if (!start.await(10, TimeUnit.SECONDS)) { throw new IllegalStateException("Start timed out"); }
                try {
                    authService.register(request);
                    return true;
                } catch (BusinessException exception) {
                    assertThat(exception.getMessage()).isEqualTo("Username already exists");
                    return false;
                }
            };
            var first = executor.submit(register);
            var second = executor.submit(register);
            start.countDown();
            assertThat(first.get(15, TimeUnit.SECONDS)).isNotEqualTo(second.get(15, TimeUnit.SECONDS));
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users WHERE username = ?", Long.class, username)).isEqualTo(1L);
        } finally {
            jdbc.update("DELETE FROM users WHERE username = ?", username);
        }
    }

    private ResultActions postJson(String path, Object body) throws Exception {
        return mvc.perform(post(path).contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsBytes(body)));
    }

    private void register(String username) throws Exception {
        postJson("/api/auth/register", Map.of("username", username, "password", "password123", "nickname", "Reader"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
    }

    private JsonNode login(String username) throws Exception {
        var result = postJson("/api/auth/login", Map.of("username", username, "password", "password123"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.passwordHash").doesNotExist())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray()).get("data");
    }

    private void unauthorizedToken(String token) throws Exception {
        mvc.perform(get("/api/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value(401));
    }
}
