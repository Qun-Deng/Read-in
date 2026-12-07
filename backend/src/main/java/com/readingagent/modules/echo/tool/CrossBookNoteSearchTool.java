package com.readingagent.modules.echo.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.echo.model.RelatedNoteEvidence;
import com.readingagent.modules.note.mapper.NoteMapper;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

@Component
public class CrossBookNoteSearchTool
        implements ReadOnlyAgentTool<CrossBookNoteSearchInput, List<RelatedNoteEvidence>> {
    private static final int CANDIDATE_LIMIT = 200;
    private static final double MIN_SIMILARITY = 0.08;

    private final NoteMapper noteMapper;

    public CrossBookNoteSearchTool(NoteMapper noteMapper) {
        this.noteMapper = noteMapper;
    }

    @Override
    public List<RelatedNoteEvidence> execute(CrossBookNoteSearchInput input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        String query = normalize(input.query());
        if (query.isBlank()) {
            return List.of();
        }
        if (input.limit() < 1 || input.limit() > 20) {
            throw new BusinessException("Echo note limit must be between 1 and 20");
        }
        var recent = input.sameBook()
                ? noteMapper.findRecentSameBookNotes(userId, input.sourceNoteId(), input.sourceBookId(), CANDIDATE_LIMIT)
                : noteMapper.findRecentOtherBookNotes(userId, input.sourceNoteId(), input.sourceBookId(), CANDIDATE_LIMIT);
        return recent.stream()
                .map(note -> new RelatedNoteEvidence(
                        note.id(),
                        note.bookId(),
                        note.bookTitle(),
                        note.cfiRange(),
                        note.chapterTitle(),
                        note.quoteText(),
                        note.noteContent(),
                        similarity(query, normalize(nullToEmpty(note.quoteText()) + " "
                                + nullToEmpty(note.noteContent()) + " "
                                + nullToEmpty(note.chapterTitle())))))
                .filter(note -> note.similarity() >= MIN_SIMILARITY)
                .sorted(Comparator.comparingDouble(RelatedNoteEvidence::similarity).reversed()
                        .thenComparing(RelatedNoteEvidence::noteId))
                .limit(input.limit())
                .toList();
    }

    private String normalize(String value) {
        if (value == null) {
            return "";
        }
        return value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    private String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private double similarity(String left, String right) {
        Set<String> leftPairs = pairs(left);
        Set<String> rightPairs = pairs(right);
        if (leftPairs.isEmpty() || rightPairs.isEmpty()) {
            return 0;
        }
        Set<String> intersection = new HashSet<>(leftPairs);
        intersection.retainAll(rightPairs);
        Set<String> union = new HashSet<>(leftPairs);
        union.addAll(rightPairs);
        return union.isEmpty() ? 0 : (double) intersection.size() / union.size();
    }

    private Set<String> pairs(String value) {
        Set<String> pairs = new HashSet<>();
        int length = value.length();
        for (int index = 0; index + 1 < length; index++) {
            pairs.add(value.substring(index, index + 2));
        }
        return pairs;
    }
}
