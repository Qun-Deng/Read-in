package com.readingagent.modules.echo.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import com.readingagent.modules.note.mapper.NoteMapper;
import org.springframework.stereotype.Component;

@Component
public class SourceNoteTool implements ReadOnlyAgentTool<SourceNoteInput, SourceNoteEvidence> {
    public static final class MissingSource extends BusinessException {
        private MissingSource() {
            super(404, "Note not found");
        }
    }

    private final NoteMapper noteMapper;

    public SourceNoteTool(NoteMapper noteMapper) {
        this.noteMapper = noteMapper;
    }

    @Override
    public SourceNoteEvidence execute(SourceNoteInput input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        var note = noteMapper.findWithBook(userId, input.noteId());
        if (note == null) {
            throw new MissingSource();
        }
        return new SourceNoteEvidence(
                note.id(),
                note.bookId(),
                note.bookTitle(),
                note.cfiRange(),
                note.chapterTitle(),
                note.quoteText(),
                note.noteContent());
    }
}
