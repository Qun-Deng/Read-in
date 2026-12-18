package com.readingagent.modules.graph.messaging;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.graph.index.ConceptIndexer;
import com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent;
import org.springframework.stereotype.Service;

@Service
public class KnowledgeSourceHandler {
    static final String CONSUMER_NAME = "knowledge-source-saved";

    private final GraphWork work;
    private final ConceptIndexer indexer;

    public KnowledgeSourceHandler(GraphWork work, ConceptIndexer indexer) {
        this.work = work;
        this.indexer = indexer;
    }

    public void handle(KnowledgeSourceSavedEvent event) {
        UserContext.runAs(event.userId(), () -> work.consume(CONSUMER_NAME, event.eventKey(),
                () -> indexer.prepare(event.userId(), event.sourceType(), event.refId())));
    }
}
