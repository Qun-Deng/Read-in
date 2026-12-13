package com.readingagent.modules.readingagent;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.readingagent.model.ReadingAgentResponseVO.TurnUsage;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
class AgentUsageMigrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @Test
    void restoresOnlyAttributableForegroundUsageWithoutInventingMissingCosts() throws Exception {
        var db = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(db).target("33").load().migrate();
        var jdbc = new JdbcTemplate(db);
        long user = jdbc.queryForObject("INSERT INTO users(username,password_hash) VALUES ('reader','x') RETURNING id",
                Long.class);
        long session = jdbc.queryForObject("INSERT INTO chat_sessions(user_id,scope) VALUES (?,'LIBRARY') RETURNING id",
                Long.class, user);
        UUID request = UUID.randomUUID();
        for (var id : new UUID[] {request, UUID.randomUUID()}) {
            jdbc.update("""
                    INSERT INTO chat_messages(user_id, session_id, request_id, role, content, status)
                    VALUES (?, ?, ?, 'ASSISTANT', 'answer', 'COMPLETED')
                    """, user, session, id);
        }
        long run = jdbc.queryForObject("""
                INSERT INTO agent_runs(user_id, session_id, request_id, agent_name, status, duration_ms)
                VALUES (?, ?, ?, 'READING_AGENT', 'COMPLETED', 78) RETURNING id
                """, Long.class, user, session, request);
        jdbc.update("""
                INSERT INTO ai_usage_events(user_id, run_id, phase, call_type, provider, model, status,
                                            usage_source, total_tokens, cost_usd)
                VALUES (?, ?, 'ANSWER', 'CHAT', 'test', 'main', 'SUCCESS', 'ACTUAL', 15, 0.05),
                       (?, ?, 'ASSESS', 'CHAT', 'test', 'small', 'SUCCESS', 'ACTUAL', 10, NULL),
                       (?, ?, 'TITLE', 'CHAT', 'test', 'small', 'SUCCESS', 'ACTUAL', 40, 0.01)
                """, user, run, user, run, user, run);
        Flyway.configure().dataSource(db).load().migrate();
        String saved = jdbc.queryForObject("SELECT agent_usage::text FROM chat_messages WHERE agent_usage IS NOT NULL",
                String.class);
        assertThat(new ObjectMapper().readValue(saved, TurnUsage.class))
                .isEqualTo(new TurnUsage(run, "main", null, null, 25, null, 78, false));
    }
}
