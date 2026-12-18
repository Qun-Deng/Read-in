package com.readingagent.modules.graph.index;

import com.readingagent.common.scheduling.ClusterTasks;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "graph.backfill.enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeBackfillScheduler {
    private final KnowledgeBackfill backfill;
    private final ClusterTasks cluster;

    public KnowledgeBackfillScheduler(KnowledgeBackfill backfill, ClusterTasks cluster) {
        this.backfill = backfill;
        this.cluster = cluster;
    }

    @Scheduled(scheduler = "knowledgeBackfillSchedulerPool",
            initialDelayString = "${graph.backfill.interval-ms:300000}",
            fixedDelayString = "${graph.backfill.interval-ms:300000}")
    public void run() {
        cluster.exclusive("knowledge-backfill", backfill::runOnce);
    }
}
