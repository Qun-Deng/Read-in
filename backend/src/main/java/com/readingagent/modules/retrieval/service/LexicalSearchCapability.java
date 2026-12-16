package com.readingagent.modules.retrieval.service;

import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Detects whether the PostgreSQL PGroonga extension is installed in the current database.
 * Allows seamless use of PGroonga CJK full-text search on PGroonga-enabled instances while
 * falling back cleanly to pg_trgm + literal matching on plain pgvector instances.
 */
@Component
public class LexicalSearchCapability {
    private static final Logger log = LoggerFactory.getLogger(LexicalSearchCapability.class);

    private final JdbcTemplate jdbc;
    private final boolean expandPassages;
    private final boolean expandHybrid;
    private final AtomicReference<Boolean> pgroongaAvailable = new AtomicReference<>();

    public LexicalSearchCapability(JdbcTemplate jdbc, boolean expandPassages) {
        this(jdbc, expandPassages, false);
    }

    @Autowired
    public LexicalSearchCapability(JdbcTemplate jdbc,
                                   @Value("${retrieval.passage-bigrams:false}") boolean expandPassages,
                                   @Value("${retrieval.hybrid-bigrams:false}") boolean expandHybrid) {
        this.jdbc = jdbc;
        this.expandPassages = expandPassages;
        this.expandHybrid = expandHybrid;
    }

    public static LexicalSearchCapability fixed(boolean pgroongaAvailable) {
        LexicalSearchCapability capability = new LexicalSearchCapability(null, false);
        capability.pgroongaAvailable.set(pgroongaAvailable);
        return capability;
    }

    /** Expanded terms improve lexical fallback but can displace vector hits under RRF. */
    public String lexicalPassageQuery(String raw) {
        return expandPassages ? PgroongaQuerySanitizer.expandedPassageQuery(raw)
                : PgroongaQuerySanitizer.toQuery(raw);
    }

    public String hybridPassageQuery(String raw) {
        return expandHybrid ? PgroongaQuerySanitizer.expandedPassageQuery(raw)
                : PgroongaQuerySanitizer.toQuery(raw);
    }

    public boolean isPgroongaAvailable() {
        Boolean cached = pgroongaAvailable.get();
        if (cached != null) {
            return cached;
        }
        boolean detected = probePgroonga();
        pgroongaAvailable.compareAndSet(null, detected);
        return pgroongaAvailable.get();
    }

    private boolean probePgroonga() {
        if (jdbc == null) {
            return false;
        }
        try {
            Boolean exists = jdbc.queryForObject(
                    "SELECT EXISTS (SELECT 1 FROM pg_extension WHERE extname = 'pgroonga')",
                    Boolean.class);
            boolean available = Boolean.TRUE.equals(exists);
            log.info("Lexical search engine initialized: {}", available ? "PGroonga" : "pg_trgm fallback");
            return available;
        } catch (RuntimeException exception) {
            log.debug("Unable to probe PGroonga extension, using pg_trgm fallback: {}", exception.getMessage());
            return false;
        }
    }
}
