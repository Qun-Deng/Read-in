package com.readingagent.modules.memory.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

@Service
public class MemorySources {
    public record Book(long id, String title) {}
    public record Message(long id, String role, String content) {}
    public record Context(List<Book> books, List<Message> messages, boolean hasMore) {}

    private final JdbcTemplate jdbc;

    public MemorySources(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Context read(long memory, long before) {
        long owner = UserContext.getUserId();
        if (!Boolean.TRUE.equals(jdbc.queryForObject("""
                SELECT EXISTS(SELECT FROM reader_memories WHERE id=? AND user_id=?
                   AND status IN ('ACTIVE','DISABLED') AND valid_until IS NULL)
                """, Boolean.class, memory, owner))) {
            throw new BusinessException(404, "记忆不存在");
        }
        var books = jdbc.query("""
                SELECT b.id,b.title FROM reader_memories m
                LEFT JOIN chat_sessions s ON s.id=m.source_session_id AND s.user_id=m.user_id
                JOIN books b ON b.user_id=m.user_id AND (b.id=ANY(m.book_ids) OR b.id=s.book_id)
                WHERE m.id=? AND m.user_id=? ORDER BY b.id
                """, (rs, i) -> new Book(rs.getLong(1), rs.getString(2)), memory, owner);
        var messages = jdbc.query("""
                SELECT c.id,c.role,c.content FROM reader_memories m
                JOIN chat_messages c ON c.session_id=m.source_session_id AND c.user_id=m.user_id
                WHERE m.id=? AND m.user_id=? AND c.status='COMPLETED' AND c.id<?
                ORDER BY c.id DESC LIMIT 11
                """, (rs, i) -> new Message(rs.getLong(1), rs.getString(2), rs.getString(3)), memory, owner, before);
        return new Context(books, messages.subList(0, Math.min(10, messages.size())).reversed(), messages.size() > 10);
    }
}
