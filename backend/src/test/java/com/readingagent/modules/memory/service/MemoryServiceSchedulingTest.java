package com.readingagent.modules.memory.service;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import com.readingagent.modules.memory.repository.ReaderMemoryRepository;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.RejectedExecutionException;
import org.junit.jupiter.api.Test;

class MemoryServiceSchedulingTest {
    @Test
    void rejectedConsolidationDoesNotRunInlineOrFailTheCompletedTurn() {
        var repository = mock(ReaderMemoryRepository.class);
        var consolidator = mock(MemoryConsolidator.class);
        var memory = new MemoryService(repository, consolidator, Optional.empty(),
                task -> { throw new RejectedExecutionException(); }, true);
        memory.scheduleConsolidation(1, 2, 3, "question", "answer", List.of(), List.of());
        verifyNoInteractions(repository, consolidator);
    }
}
