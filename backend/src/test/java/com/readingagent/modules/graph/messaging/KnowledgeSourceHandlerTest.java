package com.readingagent.modules.graph.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.event.consumption.DomainEventConsumptionMapper;
import com.readingagent.modules.graph.index.ConceptIndexer;
import com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent;
import com.readingagent.modules.graph.index.KnowledgeSourceType;
import org.junit.jupiter.api.Test;

class KnowledgeSourceHandlerTest {
    private final DomainEventConsumptionMapper consumptions = mock(DomainEventConsumptionMapper.class);
    private final ConceptIndexer indexer = mock(ConceptIndexer.class);
    private final KnowledgeSourceHandler handler = new KnowledgeSourceHandler(consumptions, indexer);
    private final KnowledgeSourceSavedEvent event =
            new KnowledgeSourceSavedEvent("k1", KnowledgeSourceType.REFLECTION, 5L, 7L);

    @Test
    void indexesEachEventOnce() {
        when(consumptions.claim(KnowledgeSourceHandler.CONSUMER_NAME, "k1")).thenReturn(1, 0);
        handler.handle(event);
        handler.handle(event);
        verify(indexer).index(7L, KnowledgeSourceType.REFLECTION, 5L);
    }

    @Test
    void propagatesModelFailuresForBrokerRetry() {
        when(consumptions.claim(any(), any())).thenReturn(1);
        when(indexer.index(anyLong(), any(), anyLong())).thenThrow(new BusinessException(502, "Concept extraction failed"));
        assertThatThrownBy(() -> handler.handle(event)).isInstanceOf(BusinessException.class);
    }

    @Test
    void swallowsMissingSources() {
        when(consumptions.claim(any(), any())).thenReturn(1);
        when(indexer.index(anyLong(), any(), anyLong())).thenThrow(new BusinessException(404, "gone"));
        handler.handle(event);
        verify(consumptions, never()).claim("other", "k1");
    }
}
