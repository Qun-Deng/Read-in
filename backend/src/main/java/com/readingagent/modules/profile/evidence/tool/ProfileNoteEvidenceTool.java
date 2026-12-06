package com.readingagent.modules.profile.evidence.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.profile.evidence.mapper.ProfileEvidenceMapper;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceQuery;
import com.readingagent.modules.profile.evidence.model.ProfileNoteEvidence;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ProfileNoteEvidenceTool
        implements ReadOnlyAgentTool<ProfileEvidenceQuery, List<ProfileNoteEvidence>> {
    private final ProfileEvidenceMapper mapper;

    public ProfileNoteEvidenceTool(ProfileEvidenceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<ProfileNoteEvidence> execute(ProfileEvidenceQuery input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return mapper.recentNotes(userId, input.noteLimit()).stream()
                .map(note -> new ProfileNoteEvidence(
                        note.noteId(),
                        note.bookId(),
                        truncate(note.bookTitle(), 120),
                        truncate(note.chapterTitle(), 120),
                        truncate(note.quoteText(), 500),
                        truncate(note.noteContent(), 500),
                        note.color(),
                        note.createdAt()))
                .toList();
    }

    private String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
