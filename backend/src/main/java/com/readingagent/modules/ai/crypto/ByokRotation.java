package com.readingagent.modules.ai.crypto;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/** Explicit maintenance operation. A bad key aborts the whole batch, never deletes credentials. */
@Component
@ConditionalOnProperty(name="ai.byok.rotate-on-start",havingValue="true")
public class ByokRotation implements ApplicationRunner {
    private final JdbcTemplate db;
    private final ApiKeyEncryptor crypto;

    public ByokRotation(JdbcTemplate db,ApiKeyEncryptor crypto) {
        this.db=db;
        this.crypto=crypto;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        db.query("SELECT user_id,encrypted_key FROM user_ai_configs ORDER BY user_id FOR UPDATE",rs->{
            long user=rs.getLong(1);
            String value=crypto.decrypt(user,rs.getString(2));
            db.update("UPDATE user_ai_configs SET encrypted_key=? WHERE user_id=?",crypto.encrypt(user,value),user);
        });
    }
}
