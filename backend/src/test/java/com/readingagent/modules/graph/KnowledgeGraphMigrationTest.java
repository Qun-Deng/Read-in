package com.readingagent.modules.graph;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/** Applies V19 on top of real V18 data to check how 跨书回声 and existing notes carry over. */
@Testcontainers
class KnowledgeGraphMigrationTest {
    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @Test
    void carriesEchoesOverAndQueuesExistingSourcesForIndexing() {
        var dataSource = new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        Flyway.configure().dataSource(dataSource).target("18").load().migrate();
        var jdbc = new JdbcTemplate(dataSource);

        long user = jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES ('mig', 'x') RETURNING id", Long.class);
        long bookA = book(jdbc, user, "A");
        long bookB = book(jdbc, user, "B");
        long source = note(jdbc, user, bookA, "source");
        long saved = note(jdbc, user, bookB, "saved target");
        long pending = note(jdbc, user, bookB, "pending target");
        long ignored = note(jdbc, user, bookB, "ignored target");
        jdbc.update("""
                INSERT INTO reading_reflections (user_id, book_id, content) VALUES (?, ?, 'reflection')
                """, user, bookA);
        echo(jdbc, user, source, bookA, saved, "SAVED", "a");
        echo(jdbc, user, source, bookA, pending, "PENDING", "b");
        echo(jdbc, user, source, bookA, ignored, "IGNORED", "c");

        Flyway.configure().dataSource(dataSource).load().migrate();

        Map<Long, Boolean> removedByTarget = new java.util.HashMap<>();
        jdbc.query("SELECT target_note_id, removed_at IS NOT NULL AS removed, target_book_id, origin FROM knowledge_links",
                rs -> {
                    assertThat(rs.getLong("target_book_id")).isEqualTo(bookB);
                    assertThat(rs.getString("origin")).isEqualTo("MIGRATED");
                    removedByTarget.put(rs.getLong("target_note_id"), rs.getBoolean("removed"));
                });
        assertThat(removedByTarget).containsExactlyInAnyOrderEntriesOf(Map.of(saved, false, pending, false, ignored, true));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM knowledge_sources WHERE indexed_at IS NULL AND source_type = 'NOTE'", Long.class))
                .isEqualTo(4);
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM knowledge_sources WHERE source_type = 'REFLECTION'", Long.class))
                .isEqualTo(1);

        // Deleting a note removes its source row and every link touching it.
        jdbc.update("DELETE FROM reading_notes WHERE id = ?", source);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_links", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM knowledge_sources WHERE note_id = ?", Long.class, source)).isZero();
    }

    private static long book(JdbcTemplate jdbc, long user, String title) {
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size,
                                   content_type, reading_status)
                VALUES (?, ?, ?, ?, ?, 1, 'application/epub+zip', 'UNREAD') RETURNING id
                """, Long.class, user, title, title + ".epub", "k/" + title, (title.equals("A") ? "a" : "b").repeat(64));
    }

    private static long note(JdbcTemplate jdbc, long user, long book, String quote) {
        return jdbc.queryForObject("""
                INSERT INTO reading_notes (user_id, book_id, cfi, quote, color)
                VALUES (?, ?, 'epubcfi(/6/2)', ?, 'YELLOW') RETURNING id
                """, Long.class, user, book, quote);
    }

    private static void echo(JdbcTemplate jdbc, long user, long source, long sourceBook, long target,
                             String status, String key) {
        jdbc.update("""
                INSERT INTO cross_book_echoes (user_id, source_note_id, source_book_id, candidate_type,
                    candidate_note_id, relation_type, explanation, status, dedup_key, ignored_at)
                VALUES (?, ?, ?, 'NOTE', ?, 'COMPLEMENT', 'because', ?, ?, CASE WHEN ? = 'IGNORED' THEN now() END)
                """, user, source, sourceBook, target, status, key.repeat(64), status);
    }
}
