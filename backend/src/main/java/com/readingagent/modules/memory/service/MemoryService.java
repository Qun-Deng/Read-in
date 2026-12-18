package com.readingagent.modules.memory.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import com.readingagent.modules.memory.repository.ReaderMemoryRepository;
import com.readingagent.modules.memory.service.MemoryConsolidator.ExtractedMemory;
import com.readingagent.modules.memory.service.MemoryConsolidator.MemoryOperation;
import com.readingagent.modules.memory.service.MemoryConsolidator.ResolutionDecision;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class MemoryService {
    private static final Logger log = LoggerFactory.getLogger(MemoryService.class);
    private static final int DEFAULT_RECALL_LIMIT = 3;
    private static final int MEM0_CANDIDATE_LIMIT = 5;
    private static final int DREAMING_REFRESH_THRESHOLD = 5;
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
    private final ReaderMemoryBriefService briefService;
    private final ConcurrentHashMap<Long, AtomicInteger> pendingBriefMutations = new ConcurrentHashMap<>();

    public MemoryService(
            ReaderMemoryRepository repository,
            MemoryConsolidator consolidator,
            Optional<EmbeddingClient> embeddingClient,
            @Qualifier("memoryExecutor") Executor executor,
            @Value("${memory.consolidation.enabled:true}") boolean consolidationEnabled) {
        this(repository, consolidator, embeddingClient, executor, consolidationEnabled,
                Optional.empty(), Optional.empty());
    }

    public MemoryService(
            ReaderMemoryRepository repository,
            MemoryConsolidator consolidator,
            Optional<EmbeddingClient> embeddingClient,
            @Qualifier("memoryExecutor") Executor executor,
            @Value("${memory.consolidation.enabled:true}") boolean consolidationEnabled,
            Optional<QueryEmbeddingCache> queryEmbeddingCache) {
        this(repository, consolidator, embeddingClient, executor, consolidationEnabled,
                queryEmbeddingCache, Optional.empty());
    }

    @Autowired
    public MemoryService(
            ReaderMemoryRepository repository,
            MemoryConsolidator consolidator,
            Optional<EmbeddingClient> embeddingClient,
            @Qualifier("memoryExecutor") Executor executor,
            @Value("${memory.consolidation.enabled:true}") boolean consolidationEnabled,
            Optional<QueryEmbeddingCache> queryEmbeddingCache,
            Optional<ReaderMemoryBriefService> briefService) {
        this.repository = repository;
        this.consolidator = consolidator;
        this.embeddingClient = embeddingClient;
        this.executor = executor;
        this.consolidationEnabled = consolidationEnabled;
        this.queryEmbeddingCache = queryEmbeddingCache == null ? null : queryEmbeddingCache.orElse(null);
        this.briefService = briefService == null ? null : briefService.orElse(null);
    }

    public String recallPreference(long userId, String question) {
        var matches = repository.recallPreferences(userId, question);
        if (matches.isEmpty()) return "当前没有找到相关的有效偏好，无法确认你以前的要求。";
        if (matches.size() > 1) return "有多条相关偏好，无法确定你指哪一条。请说明是哪本书或哪种阅读情境。";
        String content = matches.getFirst().content().strip().replaceAll("\\s+", " ")
                .replaceAll("([\\\\`*_{}\\[\\]()<>#!|~])", "\\\\$1");
        return "自动记忆中记录的偏好是：" + content;
    }

    public MemorySnapshot loadForTurn(long userId, long sessionId, String question) {
        return loadForTurn(userId, sessionId, question, null);
    }

    public MemorySnapshot loadForTurn(long userId, long sessionId, String question, Long activeBookId) {
        try {
            String summary = repository.findSessionSummary(userId, sessionId)
                    .map(ReaderMemoryRepository.SessionSummary::summary)
                    .filter(s -> s != null && !s.isBlank())
                    .orElse(null);
            String queryVector = embedQuerySafe(question);
            List<String> memories = repository.recall(userId, question, queryVector, activeBookId, DEFAULT_RECALL_LIMIT)
                    .stream()
                    .map(m -> "[%s] %s".formatted(m.type().name(), m.content()))
                    .toList();
            return new MemorySnapshot(summary, memories);
        } catch (RuntimeException exception) {
            TaskCancellation.propagate(exception);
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
        if (!consolidationEnabled || Thread.currentThread().isInterrupted()) {
            return;
        }
        AiCallContext.Snapshot asyncContext = AiCallContext.current().withPhase(AiPhase.MEMORY);
        try {
            executor.execute(() -> UserContext.runAs(userId, () -> AiCallContext.runWith(asyncContext, () -> {
                try {
                    consolidateNow(userId, sessionId, keepRecentMessages, question, answer, bookIds, bookTitles);
                } catch (RuntimeException exception) {
                    log.warn("Async memory consolidation stopped for session {}: {}", sessionId,
                            exception.getClass().getSimpleName());
                }
            })));
        } catch (RejectedExecutionException busy) {
            // Optional work must neither run inline nor fail an already completed turn.
            log.warn("Memory executor busy; skipping consolidation for session {}", sessionId);
        }
    }

    public void consolidateNow(
            long userId,
            long sessionId,
            int keepRecentMessages,
            String question,
            String answer,
            List<Long> bookIds,
            List<String> bookTitles) {
        TaskCancellation.check();
        var existing = repository.findSessionSummary(userId, sessionId)
                .orElse(new ReaderMemoryRepository.SessionSummary(null, null));
        var overflow = repository.findOverflowMessages(userId, sessionId, keepRecentMessages, existing.throughMessageId());
        int mutations = 0;
        if (!overflow.isEmpty()) {
            var overflowHistory = overflow.stream()
                    .map(ReaderMemoryRepository.IndexedHistoryMessage::toHistoryMessage)
                    .toList();
            // Pre-Compaction Flush: rescue durable insights BEFORE truncating messages into rolling_summary.
            List<ExtractedMemory> flushed = consolidator.flushBeforeCompaction(overflowHistory, bookTitles);
            if (flushed != null) {
                for (ExtractedMemory item : flushed) {
                    if (applyMem0Resolution(userId, sessionId, bookIds, item)) {
                        mutations++;
                    }
                }
            }
            TaskCancellation.check();
            consolidator.summarizeConversation(existing.summary(), overflowHistory).ifPresent(summary -> {
                TaskCancellation.check();
                repository.saveSessionSummary(userId, sessionId, summary, overflow.getLast().id());
            });
        }
        TaskCancellation.check();
        Optional<ExtractedMemory> extracted = consolidator.extractEpisodicMemory(question, answer, bookTitles);
        if (extracted.isPresent() && applyMem0Resolution(userId, sessionId, bookIds, extracted.get())) {
            mutations++;
        }
        TaskCancellation.check();
        if (mutations > 0 && briefService != null) {
            int count = pendingBriefMutations
                    .computeIfAbsent(userId, ignored -> new AtomicInteger(0))
                    .addAndGet(mutations);
            if (count >= DREAMING_REFRESH_THRESHOLD) {
                pendingBriefMutations.get(userId).set(0);
                try {
                    briefService.refreshForUser(userId);
                } catch (RuntimeException exception) {
                    log.debug("Background MEMORY.md dreaming refresh skipped: {}", exception.getMessage());
                }
            }
        }
    }

    /**
     * Applies Mem0 4-state reconciliation (ADD / UPDATE with non-destructive temporal supersession /
     * DELETE / NOOP) against Top-5 similar active memories.
     */
    public boolean applyMem0Resolution(
            long userId,
            Long sessionId,
            List<Long> bookIds,
            ExtractedMemory candidate) {
        TaskCancellation.check();
        if (candidate == null || candidate.content() == null || candidate.content().isBlank()) {
            return false;
        }
        if (repository.suppressed(userId, candidate.content())) return false;
        String candidateVector = embedDocumentSafe(candidate.content());
        TaskCancellation.check();
        List<ReaderMemoryVO> similar = repository.findSimilarActive(
                userId, candidate.content(), candidateVector, MEM0_CANDIDATE_LIMIT);
        ResolutionDecision rawDecision = consolidator.resolveOperation(candidate, similar);
        TaskCancellation.check();
        ResolutionDecision decision = rawDecision != null && rawDecision.operation() != null
                ? rawDecision
                : new ResolutionDecision(MemoryOperation.ADD, null, candidate.content(), candidate.salience());
        if (decision.operation() == MemoryOperation.NOOP) {
            return false;
        }
        return switch (decision.operation()) {
            case ADD, UPDATE -> {
                String content = decision.content() != null && !decision.content().isBlank()
                        ? decision.content() : candidate.content();
                String vec = content.equals(candidate.content()) ? candidateVector : embedDocumentSafe(content);
                TaskCancellation.check();
                yield repository.reconcile(userId, candidate.type(), candidate.content(), content, sessionId,
                        bookIds, vec, decision.salience(),
                        decision.operation() == MemoryOperation.UPDATE ? decision.targetMemoryId() : null) != null;
            }
            case DELETE -> decision.targetMemoryId() != null && repository.forget(userId, decision.targetMemoryId());
            case NOOP -> false;
        };
    }

    public List<ReaderMemoryVO> listActive() {
        return repository.listActive(currentUserId(), 50);
    }

    public List<ReaderMemoryVO> managed() {
        return repository.managed(currentUserId());
    }

    @Transactional
    public void setEnabled(long id, boolean enabled) {
        long owner = currentUserId();
        if (!repository.setEnabled(owner, id, enabled)) throw new BusinessException(404, "记忆不存在");
        if (briefService != null) briefService.refreshForUser(owner);
    }

    @Transactional
    public void forget(Long memoryId) {
        Long userId = currentUserId();
        repository.lock(userId);
        if (memoryId == null || memoryId <= 0 || !repository.markForgotten(userId, memoryId, true)) {
            throw new BusinessException(404, "Memory not found");
        }
        if (briefService != null) briefService.refreshForUser(userId);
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
            TaskCancellation.propagate(exception);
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
            TaskCancellation.propagate(exception);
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
