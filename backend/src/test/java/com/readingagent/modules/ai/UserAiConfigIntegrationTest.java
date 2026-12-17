package com.readingagent.modules.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.ai.crypto.ApiKeyEncryptor;
import com.readingagent.modules.ai.routing.UserAiModelRouter;
import io.jsonwebtoken.Jwts;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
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
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class UserAiConfigIntegrationTest {
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
        String key=Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        registry.add("ai.byok.encryption-key",()->key);
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ApiKeyEncryptor encryptor;
    @Autowired UserAiModelRouter router;

    @Test
    void requiresAuthenticationForDeepSeekSettings() throws Exception {
        mvc.perform(get("/api/settings/deepseek"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rotatesWithoutChangingOwnerModelOrDisplayedSuffix() throws Exception {
        var reader=registerAndLogin("rotation_"+shortId());
        var previous=new ApiKeyEncryptor("legacy-jwt","","",true);
        String stored="v1:kCNpQcTBJm1UcNI569up2J6UF/GcRaOh4jwJy+z6t3JzVcn0l6Bxag==";
        String active=Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        var rotator=new ApiKeyEncryptor(Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()),active,"",true);
        jdbc.update("INSERT INTO user_ai_configs(user_id,chat_model,encrypted_key,key_suffix) VALUES (?,'deepseek-flash',?,'alue')",
                reader.id(),rotator.encrypt(reader.id(),previous.decrypt(reader.id(),stored)));
        String next=Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        var rotating=new ApiKeyEncryptor(Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()),next,active,false);
        new com.readingagent.modules.ai.crypto.ByokRotation(jdbc,rotating).run(null);
        var current=new ApiKeyEncryptor(Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()),next,"",false);
        assertThat(current.decrypt(reader.id(),jdbc.queryForObject(
                "SELECT encrypted_key FROM user_ai_configs WHERE user_id=? AND key_suffix='alue' AND chat_model='deepseek-flash'",
                String.class,reader.id()))).isEqualTo("legacy-value");
    }

    @Test
    void managesEncryptedDeepSeekConfigWithUserIsolationAndRouting() throws Exception {
        AuthenticatedUser reader = registerAndLogin("ds_a_" + shortId());
        AuthenticatedUser other = registerAndLogin("ds_b_" + shortId());
        String apiKey = "sk-deepseek-personal-key-9876";

        mvc.perform(get("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.model").value("deepseek-flash"))
                .andExpect(jsonPath("$.data.keySuffix").isEmpty());

        // Reject unsupported model and missing initial key.
        mvc.perform(put("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("model", "unknown-model", "apiKey", apiKey))))
                .andExpect(status().isBadRequest());

        Map<String, Object> missingKey = new LinkedHashMap<>();
        missingKey.put("model", "deepseek-flash");
        missingKey.put("apiKey", null);
        mvc.perform(put("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(missingKey)))
                .andExpect(status().isBadRequest());

        mvc.perform(put("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("model", "deepseek-flash", "apiKey", "short"))))
                .andExpect(status().isBadRequest());

        // Save valid key and verify ciphertext at rest + masked response.
        String savedBody = mvc.perform(put("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("model", "deepseek-flash", "apiKey", apiKey))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.model").value("deepseek-flash"))
                .andExpect(jsonPath("$.data.keySuffix").value("9876"))
                .andReturn().getResponse().getContentAsString();
        assertThat(savedBody).doesNotContain(apiKey);

        String storedEncrypted = jdbc.queryForObject(
                "SELECT encrypted_key FROM user_ai_configs WHERE user_id = ?", String.class, reader.id());
        assertThat(storedEncrypted).startsWith("v2:").doesNotContain(apiKey);
        assertThat(encryptor.decrypt(reader.id(),storedEncrypted)).isEqualTo(apiKey);

        // Update model without resending the key.
        Map<String, Object> switchModel = new LinkedHashMap<>();
        switchModel.put("model", "deepseek-v4-pro");
        switchModel.put("apiKey", null);
        mvc.perform(put("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(switchModel)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(true))
                .andExpect(jsonPath("$.data.model").value("deepseek-v4-pro"))
                .andExpect(jsonPath("$.data.keySuffix").value("9876"));

        // Verify per-user isolation and routing.
        mvc.perform(get("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false));

        ChatModel systemModel = router.resolveChatModel(null);
        ChatModel otherModel = router.resolveChatModel(other.id());
        ChatModel readerModel = router.resolveChatModel(reader.id());
        assertThat(otherModel).isSameAs(systemModel);
        assertThat(readerModel).isInstanceOf(OpenAiChatModel.class).isNotSameAs(systemModel);
        assertThat(readerModel.getDefaultOptions().getModel()).isEqualTo("deepseek-v4-pro");

        // Remove key restores default model.
        mvc.perform(delete("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk());

        mvc.perform(get("/api/settings/deepseek")
                        .header(HttpHeaders.AUTHORIZATION, bearer(reader)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.model").value("deepseek-flash"))
                .andExpect(jsonPath("$.data.keySuffix").isEmpty());

        assertThat(router.resolveChatModel(reader.id())).isSameAs(systemModel);
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk());
        String body = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("username", username, "password", "password123"))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        JsonNode data = json.readTree(body).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private static String bearer(AuthenticatedUser user) {
        return "Bearer " + user.token();
    }

    private static String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }

    private record AuthenticatedUser(long id, String token) {}
}
