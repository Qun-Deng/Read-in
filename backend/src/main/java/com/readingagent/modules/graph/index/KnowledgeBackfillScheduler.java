package com.readingagent.modules.graph.index;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "graph.backfill.enabled", havingValue = "true", matchIfMissing = true)
public class KnowledgeBackfillScheduler {
    private final KnowledgeBackfill backfill;
    @org.springframework.beans.factory.annotation.Autowired
    private com.readingagent.common.scheduling.ClusterTasks cluster;

    public KnowledgeBackfillScheduler(KnowledgeBackfill backfill) {
        this.backfill = backfill;
    }

    @Scheduled(initialDelayString = "${graph.backfill.interval-ms:300000}",
            fixedDelayString = "${graph.backfill.interval-ms:300000}")
    public void run() {
        cluster.exclusive("knowledge-backfill",backfill::runOnce);
    }
}
