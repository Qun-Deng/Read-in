package com.readingagent.modules.echo.model;

import java.util.List;

public record EchoEvidenceBundle(
        SourceNoteEvidence source,
        List<RelatedNoteEvidence> relatedNotes,
        List<RelatedChunkEvidence> relatedChunks) {
}
