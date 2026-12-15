package com.readingagent.modules.chat.model.vo;

import com.readingagent.modules.rag.context.ContextCitation;

public record ChatCitationVO(
        String label,
        Long chunkId,
        Long bookId,
        String chapterTitle,
        Integer spineIndex,
        Integer chunkIndex,
        String excerpt) {

    public static ChatCitationVO from(ContextCitation citation) {
        return new ChatCitationVO(
                citation.citationId(),
                citation.chunkId(),
                citation.bookId(),
                citation.anchor().chapterTitle(),
                citation.anchor().spineIndex(),
                citation.anchor().chunkIndex(),
                citation.anchor().excerpt());
    }
}
