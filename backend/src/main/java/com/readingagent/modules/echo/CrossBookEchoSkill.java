package com.readingagent.modules.echo;

import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.echo.model.EchoEvidenceBundle;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchInput;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchTool;
import com.readingagent.modules.echo.tool.CrossBookNoteSearchInput;
import com.readingagent.modules.echo.tool.CrossBookNoteSearchTool;
import com.readingagent.modules.echo.tool.SourceNoteInput;
import com.readingagent.modules.echo.tool.SourceNoteTool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class CrossBookEchoSkill {
    private static final int NOTE_EVIDENCE_LIMIT = 6;
    private static final int CHUNK_EVIDENCE_LIMIT = 6;

    private final SourceNoteTool sourceNoteTool;
    private final CrossBookNoteSearchTool noteSearchTool;
    private final CrossBookChunkSearchTool chunkSearchTool;
    private final AgentBudgetSpec budget;

    public CrossBookEchoSkill(
            SourceNoteTool sourceNoteTool,
            CrossBookNoteSearchTool noteSearchTool,
            CrossBookChunkSearchTool chunkSearchTool,
            @Value("${echo.agent.max-steps:4}") int maxSteps,
            @Value("${echo.agent.max-tool-calls:3}") int maxToolCalls,
            @Value("${echo.agent.timeout-ms:20000}") long timeoutMs) {
        this.sourceNoteTool = sourceNoteTool;
        this.noteSearchTool = noteSearchTool;
        this.chunkSearchTool = chunkSearchTool;
        this.budget = new AgentBudgetSpec(maxSteps, maxToolCalls, timeoutMs);
    }

    public EchoEvidenceBundle collect(Long sourceNoteId) {
        AgentRunBudget run = new AgentRunBudget(budget);
        var source = run.call(sourceNoteTool, new SourceNoteInput(sourceNoteId));
        String query = String.join(" ",
                source.quoteText() == null ? "" : source.quoteText(),
                source.noteContent() == null ? "" : source.noteContent(),
                source.chapterTitle() == null ? "" : source.chapterTitle());
        var notes = run.call(noteSearchTool,
                new CrossBookNoteSearchInput(query, source.noteId(), source.bookId(), NOTE_EVIDENCE_LIMIT));
        var chunks = run.call(chunkSearchTool,
                new CrossBookChunkSearchInput(query, source.bookId(), CHUNK_EVIDENCE_LIMIT));
        return new EchoEvidenceBundle(source, notes, chunks);
    }
}
