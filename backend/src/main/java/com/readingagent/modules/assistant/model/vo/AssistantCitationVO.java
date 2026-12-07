package com.readingagent.modules.assistant.model.vo;

import com.readingagent.modules.assistant.model.EvidenceItem;

/** refId is the note, reflection or chunk id, by type. */
public record AssistantCitationVO(
        String label,
        EvidenceItem.EvidenceType type,
        Long refId,
        Long bookId,
        String bookTitle,
        String chapterTitle,
        String excerpt,
        String cfi,
        Integer spineIndex) {

    static final int EXCERPT_LENGTH = 160;

    public static AssistantCitationVO from(EvidenceItem item) {
        Long refId = switch (item.type()) {
            case NOTE -> item.noteId();
            case REFLECTION -> item.reflectionId();
            case PASSAGE -> item.chunkId();
        };
        return new AssistantCitationVO(item.label(), item.type(), refId, item.bookId(), item.bookTitle(),
                item.chapterTitle(), excerpt(item.text()), item.cfi(), item.spineIndex());
    }

    static String excerpt(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replaceAll("\\s+", " ").strip();
        return flat.codePointCount(0, flat.length()) <= EXCERPT_LENGTH
                ? flat : flat.substring(0, flat.offsetByCodePoints(0, EXCERPT_LENGTH - 1)) + "…";
    }
}
