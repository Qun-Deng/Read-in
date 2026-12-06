package com.readingagent.modules.profile;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jsonwebtoken.Jwts;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
class ReaderProfileIntegrationTest {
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

    @Test
    void explicitPreferencesAreIdempotentVersionedAndIsolatedByAuthenticatedUser() throws Exception {
        AuthenticatedUser userA = registerAndLogin("profile_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("profile_b_" + shortId());

        mvc.perform(get("/api/profile")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.explicitPreferences").isEmpty());

        var created = mvc.perform(post("/api/profile/preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "  社科  ", "DISLIKE", userB.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.type").value("TOPIC"))
                .andExpect(jsonPath("$.data.value").value("社科"))
                .andExpect(jsonPath("$.data.origin").value("EXPLICIT"))
                .andReturn();
        long facetId = json.readTree(created.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();

        mvc.perform(post("/api/profile/preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "社科", "DISLIKE", userB.id())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(facetId));
        mvc.perform(get("/api/profile")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA)))
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.explicitPreferences.length()").value(1));
        var second = mvc.perform(post("/api/profile/preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "小说", "LIKE", null)))
                .andExpect(status().isOk())
                .andReturn();
        long secondId = json.readTree(second.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
        mvc.perform(put("/api/profile/preferences/{id}", secondId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "社科", "DISLIKE", null)))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/profile")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userB)))
                .andExpect(jsonPath("$.data.version").value(0))
                .andExpect(jsonPath("$.data.explicitPreferences").isEmpty());
        mvc.perform(put("/api/profile/preferences/{id}", facetId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(userB))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "篡改", "LIKE", null)))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/profile/preferences/{id}", facetId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(userB)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(0));

        mvc.perform(put("/api/profile/preferences/{id}", facetId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "社会议题", "LIKE", null)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.value").value("社会议题"));
        mvc.perform(get("/api/profile")
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA)))
                .andExpect(jsonPath("$.data.version").value(3));

        mvc.perform(delete("/api/profile/preferences/{id}", facetId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(4))
                .andExpect(jsonPath("$.data.explicitPreferences.length()").value(1))
                .andExpect(jsonPath("$.data.explicitPreferences[0].id").value(secondId));
        mvc.perform(delete("/api/profile/preferences/{id}", facetId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(4));
        mvc.perform(delete("/api/profile/preferences/{id}", secondId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(userA)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(5))
                .andExpect(jsonPath("$.data.explicitPreferences").isEmpty());
    }

    @Test
    void validatesPreferencesAndRequiresAuthentication() throws Exception {
        AuthenticatedUser user = registerAndLogin("p_invalid_" + shortId());
        mvc.perform(post("/api/profile/preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("UNKNOWN", "value", "LIKE", null)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/profile/preferences")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "   ", "LIKE", null)))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/profile/preferences")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(preference("TOPIC", "value", "LIKE", null)))
                .andExpect(status().isUnauthorized());
    }

    private String preference(String type, String value, String stance, Long injectedUserId)
            throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("value", value);
        body.put("stance", stance);
        if (injectedUserId != null) {
            body.put("userId", injectedUserId);
        }
        return json.writeValueAsString(body);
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

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
