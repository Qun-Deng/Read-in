package com.readingagent.modules.memory.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import com.readingagent.modules.memory.repository.ReaderMemoryRepository;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MemoryService {
    private static final Logger log = LoggerFactory.getLogger(MemoryService.class);
    private static final int DEFAULT_RECALL_LIMIT = 3;
    private static final int VECTOR_DIMENSIONS = 1536;

    public record MemorySnapshot(String rollingSummary, List<String> episodicMemories) {
        public static MemorySnapshot empty() {
            return new MemorySnapshot(null, List.of());
        }
    }

    private final ReaderMemoryRepository repository;
    private final MemoryConsolidator consolidator;
    private final Optional<EmbeddingClient> embeddingClient;
    private final Executor executor;
    private final boolean consolidationEnabled;
    private final QueryEmbeddingCache queryEmbeddingCache;

    public MemoryService(
            ReaderMemoryRepository repository,
            MemoryConsolidator consolidator,
            Optional<EmbeddingClient> embeddingClient,
            @Qualifier("chatStreamExecutor") Executor executor,
            @Value("${memory.consolidation.enabled:true}") boolean consolidationEnabled) {
        this(repository, consolidator, embeddingClient, executor, consolidationEnabled, Optional.empty());
    }

    @Autowired
    public MemoryService(
            ReaderMemoryRepository repository,
            MemoryConsolidator consolidator,
            Optional<EmbeddingClient> embeddingClient,
            @Qualifier("chatStreamExecutor") Executor executor,
            @Value("${memory.consolidation.enabled:true}") boolean consolidationEnabled,
            Optional<QueryEmbeddingCache> queryEmbeddingCache) {
        this.repository = repository;
        this.consolidator = consolidator;
        this.embeddingClient = embeddingClient;
        this.executor = executor;
        this.consolidationEnabled = consolidationEnabled;
        this.queryEmbeddingCache = queryEmbeddingCache == null ? null : queryEmbeddingCache.orElse(null);
    }

    public MemorySnapshot loadForTurn(long userId, long sessionId, String question) {
        try {
            String summary = repository.findSessionSummary(userId, sessionId)
                    .map(ReaderMemoryRepository.SessionSummary::summary)
                    .filter(s -> s != null && !s.isBlank())
                    .orElse(null);
            String queryVector = embedQuerySafe(question);
            List<String> memories = repository.recall(userId, question, queryVector, DEFAULT_RECALL_LIMIT).stream()
                    .map(m -> "[%s] %s".formatted(m.type().name(), m.content()))
                    .toList();
            return new MemorySnapshot(summary, memories);
        } catch (RuntimeException exception) {
            log.warn("Memory recall degraded cleanly: {}", exception.getMessage());
            return MemorySnapshot.empty();
        }
    }

    public void scheduleConsolidation(
            long userId,
            long sessionId,
            int keepRecentMessages,
            String question,
            String answer,
            List<Long> bookIds,
            List<String> bookTitles) {
        if (!consolidationEnabled) {
            return;
        }
        executor.execute(() -> {
            UserContext.setUserId(userId);
            try {
                consolidateNow(userId, sessionId, keepRecentMessages, question, answer, bookIds, bookTitles);
            } catch (RuntimeException exception) {
                log.warn("Async memory consolidation failed for session {}: {}", sessionId, exception.getMessage());
            } finally {
                UserContext.clear();
            }
        });
    }

    public void consolidateNow(
            long userId,
            long sessionId,
            int keepRecentMessages,
            String question,
            String answer,
            List<Long> bookIds,
            List<String> bookTitles) {
        var existing = repository.findSessionSummary(userId, sessionId)
                .orElse(new ReaderMemoryRepository.SessionSummary(null, null));
        var overflow = repository.findOverflowMessages(userId, sessionId, keepRecentMessages, existing.throughMessageId());
        if (!overflow.isEmpty()) {
            consolidator.summarizeConversation(
                    existing.summary(),
                    overflow.stream().map(ReaderMemoryRepository.IndexedHistoryMessage::toHistoryMessage).toList())
                    .ifPresent(summary -> repository.saveSessionSummary(
                            userId, sessionId, summary, overflow.getLast().id()));
        }
        consolidator.extractEpisodicMemory(question, answer, bookTitles).ifPresent(extracted -> {
            String vector = embedDocumentSafe(extracted.content());
            repository.insert(userId, extracted.type(), extracted.content(),
                    sessionId, bookIds, vector, extracted.salience());
        });
    }

    public List<ReaderMemoryVO> listActive() {
        return repository.listActive(currentUserId(), 50);
    }

    public void forget(Long memoryId) {
        Long userId = currentUserId();
        if (memoryId == null || memoryId <= 0 || !repository.forget(userId, memoryId)) {
            throw new BusinessException(404, "Memory not found");
        }
    }

    private String embedQuerySafe(String text) {
        if (queryEmbeddingCache != null) {
            return queryEmbeddingCache.embedQueryVectorJsonSafe(embeddingClient, text).orElse(null);
        }
        if (embeddingClient.isEmpty() || text == null || text.isBlank()) {
            return null;
        }
        try {
            EmbeddingClient client = embeddingClient.get();
            return formatVector(client.embed(List.of(EmbeddingClient.queryText(client, text.trim()))));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private String embedDocumentSafe(String text) {
        if (embeddingClient.isEmpty() || text == null || text.isBlank()) {
            return null;
        }
        try {
            return formatVector(embeddingClient.get().embed(List.of(text.trim())));
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private String formatVector(List<float[]> vectors) {
        if (vectors == null || vectors.size() != 1 || vectors.getFirst().length != VECTOR_DIMENSIONS) {
            return null;
        }
        float[] vector = vectors.getFirst();
        boolean nonzero = false;
        StringBuilder sb = new StringBuilder(vector.length * 10).append('[');
        for (int i = 0; i < vector.length; i++) {
            float v = vector[i];
            if (!Float.isFinite(v)) {
                return null;
            }
            nonzero |= v != 0f;
            if (i > 0) {
                sb.append(',');
            }
            sb.append(v);
        }
        return nonzero ? sb.append(']').toString() : null;
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
