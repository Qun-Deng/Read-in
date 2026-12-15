package com.readingagent.modules.readingagent;

import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;

/** Only used on an isolated clone. Keep the large immutable corpus indexed across turns. */
final class Part7Reset {
    private final JdbcTemplate db;
    private final List<String> snapshots = List.of("reader_memories", "reader_memory_briefs",
            "reading_progress", "book_chapter_digests");
    private final long session, reflection, note;

    Part7Reset(JdbcTemplate db) {
        this.db = db;
        session = max("chat_sessions");
        reflection = max("reading_reflections");
        note = max("reading_notes");
        if (db.queryForObject("SELECT count(*) FROM users",Long.class) != 3
                || max("ai_usage_events") != 0 || max("domain_outbox") != 0
                || db.queryForObject("SELECT count(*) FROM reading_notes",Long.class) != 120) {
            throw new IllegalStateException("Restore clean fixtures before evaluation");
        }
        for (String name : snapshots) db.execute("CREATE UNLOGGED TABLE p7_"+name+" AS TABLE "+name);
    }

    private long max(String name) {
        return db.queryForObject("SELECT coalesce(max(id),0) FROM "+name,Long.class);
    }

    void restore() {
        db.update("DELETE FROM reading_reflections WHERE id>?",reflection);
        db.update("DELETE FROM reading_notes WHERE id>?",note);
        db.update("DELETE FROM domain_outbox");
        db.update("DELETE FROM chat_sessions WHERE id>?",session);
        db.update("DELETE FROM ai_usage_events");
        db.update("DELETE FROM agent_runs");
        for (String name : snapshots) {
            db.update("DELETE FROM "+name);
            db.update("INSERT INTO "+name+" SELECT * FROM p7_"+name);
        }
    }
}
