package com.readingagent.modules.profile.evidence.model;

import java.util.ArrayList;
import java.util.List;

public record ProfileEvidenceBundle(
        ReadingBehaviorSummary readingBehavior,
        List<BookEngagementEvidence> books,
        List<ProfileNoteEvidence> notes,
        List<ProfileEchoEvidence> echoes) {

    public ProfileEvidenceBundle {
        books = List.copyOf(books);
        notes = List.copyOf(notes);
        echoes = List.copyOf(echoes);
    }

    public List<ProfileEvidenceRef> references() {
        List<ProfileEvidenceRef> refs = new ArrayList<>();
        readingBehavior.sessions().stream().map(ReadingSessionEvidence::evidence).forEach(refs::add);
        books.stream().map(BookEngagementEvidence::evidence).forEach(refs::add);
        notes.stream().map(ProfileNoteEvidence::evidence).forEach(refs::add);
        echoes.stream().map(ProfileEchoEvidence::evidence).forEach(refs::add);
        return List.copyOf(refs);
    }

    public boolean isEmpty() {
        return readingBehavior.totalSessions() == 0
                && books.isEmpty()
                && notes.isEmpty()
                && echoes.isEmpty();
    }
}
