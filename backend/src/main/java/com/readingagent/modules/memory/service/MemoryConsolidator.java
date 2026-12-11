package com.readingagent.modules.memory.service;

import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.model.ReaderMemoryVO;
import java.util.List;
import java.util.Optional;

public interface MemoryConsolidator {

    enum MemoryOperation {
        ADD,
        UPDATE,
        DELETE,
        NOOP
    }

    record ExtractedMemory(MemoryType type, String content, double salience) {
    }

    record ResolutionDecision(
            MemoryOperation operation,
            Long targetMemoryId,
            String content,
            double salience) {
    }

    Optional<String> summarizeConversation(String existingSummary, List<HistoryMessage> overflowMessages);

    Optional<ExtractedMemory> extractEpisodicMemory(String question, String answer, List<String> bookTitles);

    /**
     * Mem0-inspired 4-state reconciliation against Top-K similar active memories.
     * Defaults to {@link MemoryOperation#ADD} when not overridden.
     */
    default ResolutionDecision resolveOperation(ExtractedMemory candidate, List<ReaderMemoryVO> similarExisting) {
        return new ResolutionDecision(MemoryOperation.ADD, null, candidate.content(), candidate.salience());
    }

    /**
     * Pre-Compaction Flush: distills durable reader insights from messages about to be truncated
     * into {@code rolling_summary} so important viewpoints are never silently dropped.
     */
    default List<ExtractedMemory> flushBeforeCompaction(List<HistoryMessage> overflowMessages, List<String> bookTitles) {
        return List.of();
    }
}
