package com.readingagent.modules.echo;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.modules.agent.budget.AgentBudgetExceededException;
import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.echo.model.EchoEvidenceBundle;
import com.readingagent.modules.echo.model.RelatedChunkEvidence;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchInput;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchTool;
import com.readingagent.modules.echo.tool.CrossBookNoteSearchInput;
import com.readingagent.modules.echo.tool.CrossBookNoteSearchTool;
import com.readingagent.modules.echo.tool.SourceNoteInput;
import com.readingagent.modules.echo.tool.SourceNoteTool;
import com.readingagent.modules.graph.GraphWork;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Event-driven deterministic retrieval workflow invoked asynchronously when a reader saves a note.
 * Collects cross-book and same-book note/passage candidates for {@code EchoRelationJudge} and
 * {@code KnowledgeLinkWriter}; not a conversational agent.
 */
@Service
public class CrossBookEchoSkill {
    private static final Logger log = LoggerFactory.getLogger(CrossBookEchoSkill.class);
    private static final int NOTE_EVIDENCE_LIMIT = 6;
    private static final int CHUNK_EVIDENCE_LIMIT = 6;
    private static final int SAME_BOOK_NOTE_LIMIT = 4;

    private final SourceNoteTool sourceNoteTool;
    private final CrossBookNoteSearchTool noteSearchTool;
    private final CrossBookChunkSearchTool chunkSearchTool;
    private final AgentBudgetSpec budget;

    public CrossBookEchoSkill(
            SourceNoteTool sourceNoteTool,
            CrossBookNoteSearchTool noteSearchTool,
            CrossBookChunkSearchTool chunkSearchTool,
            @Value("${echo.agent.max-steps:5}") int maxSteps,
            @Value("${echo.agent.max-tool-calls:4}") int maxToolCalls,
            @Value("${echo.agent.timeout-ms:20000}") long timeoutMs) {
        this.sourceNoteTool = sourceNoteTool;
        this.noteSearchTool = noteSearchTool;
        this.chunkSearchTool = chunkSearchTool;
        this.budget = new AgentBudgetSpec(maxSteps, maxToolCalls, timeoutMs);
    }

    public EchoEvidenceBundle collect(Long sourceNoteId) {
        GraphWork.requireOutsideTransaction();
        AgentRunBudget run = new AgentRunBudget(budget);
        var source = run.call(sourceNoteTool, new SourceNoteInput(sourceNoteId));
        String query = String.join(" ",
                source.quoteText() == null ? "" : source.quoteText(),
                source.noteContent() == null ? "" : source.noteContent(),
                source.chapterTitle() == null ? "" : source.chapterTitle());
        var notes = run.call(noteSearchTool,
                new CrossBookNoteSearchInput(query, source.noteId(), source.bookId(), NOTE_EVIDENCE_LIMIT));
        var sameBookNotes = run.call(noteSearchTool,
                new CrossBookNoteSearchInput(query, source.noteId(), source.bookId(), SAME_BOOK_NOTE_LIMIT, true));
        List<RelatedChunkEvidence> chunks;
        TaskCancellation.check();
        try {
            chunks = run.call(chunkSearchTool,
                    new CrossBookChunkSearchInput(query, source.bookId(), CHUNK_EVIDENCE_LIMIT));
        } catch (AgentBudgetExceededException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            TaskCancellation.propagate(exception);
            if (!(exception instanceof BusinessException business) || business.getCode() != 503) throw exception;
            log.warn("Cross-book chunk search degraded during echo collection: {}",
                    exception.getClass().getSimpleName());
            chunks = List.of();
        }
        var allNotes = new java.util.ArrayList<>(notes);
        allNotes.addAll(sameBookNotes);
        return new EchoEvidenceBundle(source, List.copyOf(allNotes), chunks);
    }
}
