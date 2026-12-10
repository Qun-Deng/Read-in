package com.readingagent.modules.memory.service;

import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.memory.model.MemoryType;
import java.util.List;
import java.util.Optional;

public interface MemoryConsolidator {

    record ExtractedMemory(MemoryType type, String content, double salience) {
    }

    Optional<String> summarizeConversation(String existingSummary, List<HistoryMessage> overflowMessages);

    Optional<ExtractedMemory> extractEpisodicMemory(String question, String answer, List<String> bookTitles);
}
