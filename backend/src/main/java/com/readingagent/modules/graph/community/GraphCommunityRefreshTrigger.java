package com.readingagent.modules.graph.community;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.graph.GraphWork;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Tracks knowledge-graph concept and link mutations per reader and asynchronously triggers a
 * Louvain community rebuild once the configured change threshold is reached.
 * When invoked inside an active transaction, dispatch is deferred until {@code afterCommit}
 * so the rebuild always observes committed state.
 */
@Component
public class GraphCommunityRefreshTrigger {
    private static final Logger log = LoggerFactory.getLogger(GraphCommunityRefreshTrigger.class);

    private final GraphCommunityService communityService;
    private final boolean enabled;
    private final int threshold;
    private final ConcurrentHashMap<Long, AtomicInteger> pendingMutations = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Long, AtomicBoolean> inFlight = new ConcurrentHashMap<>();

    private final Executor executor;

    public GraphCommunityRefreshTrigger(
            GraphCommunityService communityService,
            @Qualifier("graphCommunityExecutor") Executor executor,
            @Value("${graph.community.auto-rebuild-enabled:true}") boolean enabled,
            @Value("${graph.community.auto-rebuild-threshold:5}") int threshold) {
        this.communityService = communityService;
        this.executor = executor;
        this.enabled = enabled;
        this.threshold = Math.max(1, threshold);
    }

    /**
     * Records one graph mutation for the given reader.
     *
     * @return {@code true} if the threshold was reached and a rebuild was scheduled.
     */
    public boolean recordMutation(long userId) {
        if (!enabled || userId <= 0) {
            return false;
        }
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            GraphWork.afterCommit(() -> committed(userId));
            return false;
        }
        return committed(userId);
    }

    private boolean committed(long userId) {
        AtomicInteger counter = pendingMutations.computeIfAbsent(userId, ignored -> new AtomicInteger());
        return counter.incrementAndGet() >= threshold && dispatchAsync(userId, counter);
    }

    private boolean dispatchAsync(long userId, AtomicInteger counter) {
        AtomicBoolean running = inFlight.computeIfAbsent(userId, ignored -> new AtomicBoolean());
        if (!running.compareAndSet(false, true)) {
            return false;
        }
        try {
            executor.execute(() -> {
                counter.set(0);
                try {
                    UserContext.runAs(userId, () -> communityService.rebuildForUser(userId));
                } catch (RuntimeException exception) {
                    log.warn("Auto community rebuild failed for user {}: {}", userId, exception.getClass().getSimpleName());
                } finally {
                    running.set(false);
                    // Even one edit may have invalidated the in-flight snapshot.
                    if (counter.get() > 0 && !Thread.currentThread().isInterrupted()) dispatchAsync(userId, counter);
                }
            });
            return true;
        } catch (RejectedExecutionException busy) {
            running.set(false);
            log.warn("Community executor busy; retaining pending mutations for user {}", userId);
            return false;
        }
    }
}
