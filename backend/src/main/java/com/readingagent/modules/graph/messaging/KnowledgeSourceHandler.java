package com.readingagent.modules.graph.messaging;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.event.consumption.DomainEventConsumptionMapper;
import com.readingagent.modules.graph.index.ConceptIndexer;
import com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class KnowledgeSourceHandler {
    static final String CONSUMER_NAME = "knowledge-source-saved";

    private final DomainEventConsumptionMapper consumptionMapper;
    private final ConceptIndexer indexer;

    public KnowledgeSourceHandler(DomainEventConsumptionMapper consumptionMapper, ConceptIndexer indexer) {
        this.consumptionMapper = consumptionMapper;
        this.indexer = indexer;
    }

    @Transactional
    public void handle(KnowledgeSourceSavedEvent event) {
        if (consumptionMapper.claim(CONSUMER_NAME, event.eventKey()) == 0) {
            return;
        }
        try {
            UserContext.setUserId(event.userId());
            indexer.index(event.userId(), event.sourceType(), event.refId());
        } catch (BusinessException exception) {
            // A missing model (503) is retried by the broker and then dead-lettered; nothing else to do here.
            if (exception.getCode() != 404) {
                throw exception;
            }
        } finally {
            UserContext.clear();
        }
    }
}
