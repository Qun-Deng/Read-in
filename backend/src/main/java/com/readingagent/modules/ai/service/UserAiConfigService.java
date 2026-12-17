package com.readingagent.modules.ai.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.ai.crypto.ApiKeyEncryptor;
import java.util.Set;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class UserAiConfigService {
    public static final String DEFAULT_MODEL = "deepseek-flash";
    private static final Set<String> MODELS = Set.of(DEFAULT_MODEL, "deepseek-v4-pro");
    private final JdbcTemplate jdbc;
    private final ApiKeyEncryptor encryptor;

    public UserAiConfigService(JdbcTemplate jdbc, ApiKeyEncryptor encryptor) {
        this.jdbc = jdbc;
        this.encryptor = encryptor;
    }

    public record Settings(boolean enabled, String model, String keySuffix) {}

    public Settings get(long userId) {
        return jdbc.query("SELECT chat_model, key_suffix FROM user_ai_configs WHERE user_id = ?",
                (rs, i) -> new Settings(true, rs.getString(1), rs.getString(2)), userId)
                .stream().findFirst().orElse(new Settings(false, DEFAULT_MODEL, null));
    }

    public Settings save(long userId, String model, String apiKey) {
        if (model == null || !MODELS.contains(model)) throw new BusinessException("不支持的 DeepSeek 模型");
        String key = apiKey == null ? "" : apiKey.trim();
        if (key.isEmpty()) {
            if (jdbc.update("UPDATE user_ai_configs SET chat_model = ? WHERE user_id = ?", model, userId) == 0) {
                throw new BusinessException("请填写 DeepSeek API Key");
            }
        } else {
            if (key.length() < 12 || key.length() > 512 || !key.chars().allMatch(c -> c > 32 && c < 127)) {
                throw new BusinessException("API Key 格式无效");
            }
            jdbc.update("""
                    INSERT INTO user_ai_configs (user_id, chat_model, encrypted_key, key_suffix)
                    VALUES (?, ?, ?, ?) ON CONFLICT (user_id) DO UPDATE SET
                    chat_model = EXCLUDED.chat_model, encrypted_key = EXCLUDED.encrypted_key,
                    key_suffix = EXCLUDED.key_suffix
                    """, userId, model, encryptor.encrypt(userId,key), key.substring(key.length() - 4));
        }
        return get(userId);
    }

    public void remove(long userId) {
        jdbc.update("DELETE FROM user_ai_configs WHERE user_id = ?", userId);
    }
}
