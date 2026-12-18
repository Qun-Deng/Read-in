package com.readingagent.modules.graph.messaging;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.graph.GraphWork;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import com.readingagent.modules.graph.index.ConceptIndexer;
import com.readingagent.modules.graph.index.KnowledgeSourceSavedEvent;
import com.readingagent.modules.graph.index.KnowledgeSourceType;
import org.junit.jupiter.api.Test;

class KnowledgeSourceHandlerTest {
    private final GraphWork work = mock(GraphWork.class);
    private final ConceptIndexer indexer = mock(ConceptIndexer.class);
    private final KnowledgeSourceHandler handler = new KnowledgeSourceHandler(work, indexer);
    private final KnowledgeSourceSavedEvent event =
            new KnowledgeSourceSavedEvent("k1", KnowledgeSourceType.REFLECTION, 5L, 7L);

    @BeforeEach
    void deliverOnce() {
        doAnswer(call -> call.<Supplier<GraphWork.Prepared<?>>>getArgument(2).get().write())
                .doNothing().when(work).consume(org.mockito.ArgumentMatchers.eq(KnowledgeSourceHandler.CONSUMER_NAME),
                        org.mockito.ArgumentMatchers.eq("k1"), any());
    }

    @Test
    void indexesEachEventOnce() {
        when(indexer.prepare(7L, KnowledgeSourceType.REFLECTION, 5L)).thenReturn(() -> true);
        handler.handle(event);
        handler.handle(event);
        verify(indexer).prepare(7L, KnowledgeSourceType.REFLECTION, 5L);
    }

    @Test
    void propagatesModelFailuresForBrokerRetry() {
        when(indexer.prepare(anyLong(), any(), anyLong())).thenThrow(new BusinessException(502, "Concept extraction failed"));
        assertThatThrownBy(() -> handler.handle(event)).isInstanceOf(BusinessException.class);
    }

    @Test
    void swallowsMissingSources() {
        when(indexer.prepare(anyLong(), any(), anyLong())).thenReturn(() -> false);
        handler.handle(event);
        verify(indexer).prepare(7L, KnowledgeSourceType.REFLECTION, 5L);
    }
}
