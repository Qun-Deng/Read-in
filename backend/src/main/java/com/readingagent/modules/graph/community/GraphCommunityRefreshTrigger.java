package com.readingagent.modules.graph.community;

import com.readingagent.common.security.UserContext;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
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

    @Autowired
    public GraphCommunityRefreshTrigger(
            GraphCommunityService communityService,
            @Value("${graph.community.auto-rebuild-enabled:true}") boolean enabled,
            @Value("${graph.community.auto-rebuild-threshold:5}") int threshold) {
        this.communityService = communityService;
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
        AtomicInteger counter = pendingMutations.computeIfAbsent(userId, ignored -> new AtomicInteger());
        int count = counter.incrementAndGet();
        if (count < threshold) {
            return false;
        }
        counter.addAndGet(-count);
        scheduleAfterCommit(userId);
        return true;
    }

    private void scheduleAfterCommit(long userId) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    dispatchAsync(userId);
                }
            });
            return;
        }
        dispatchAsync(userId);
    }

    private void dispatchAsync(long userId) {
        AtomicBoolean running = inFlight.computeIfAbsent(userId, ignored -> new AtomicBoolean());
        if (!running.compareAndSet(false, true)) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                UserContext.runAs(userId, () -> communityService.rebuildForUser(userId));
            } catch (RuntimeException exception) {
                log.warn("Auto GraphRAG community rebuild skipped for user {}: {}",
                        userId, exception.getMessage());
            } finally {
                running.set(false);
            }
        });
    }
}
