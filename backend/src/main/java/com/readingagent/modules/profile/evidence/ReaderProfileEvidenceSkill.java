package com.readingagent.modules.profile.evidence;

import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceBundle;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceQuery;
import com.readingagent.modules.profile.evidence.tool.ProfileBookEvidenceTool;
import com.readingagent.modules.profile.evidence.tool.ProfileEchoEvidenceTool;
import com.readingagent.modules.profile.evidence.tool.ProfileNoteEvidenceTool;
import com.readingagent.modules.profile.evidence.tool.ProfileReadingEvidenceTool;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class ReaderProfileEvidenceSkill {
    private static final ProfileEvidenceQuery QUERY = new ProfileEvidenceQuery(8, 5, 8, 6);

    private final ProfileReadingEvidenceTool readingTool;
    private final ProfileBookEvidenceTool bookTool;
    private final ProfileNoteEvidenceTool noteTool;
    private final ProfileEchoEvidenceTool echoTool;
    private final AgentBudgetSpec budget;

    public ReaderProfileEvidenceSkill(
            ProfileReadingEvidenceTool readingTool,
            ProfileBookEvidenceTool bookTool,
            ProfileNoteEvidenceTool noteTool,
            ProfileEchoEvidenceTool echoTool,
            @Value("${profile.evidence.max-steps:4}") int maxSteps,
            @Value("${profile.evidence.max-tool-calls:4}") int maxToolCalls,
            @Value("${profile.evidence.timeout-ms:10000}") long timeoutMs) {
        this.readingTool = readingTool;
        this.bookTool = bookTool;
        this.noteTool = noteTool;
        this.echoTool = echoTool;
        this.budget = new AgentBudgetSpec(maxSteps, maxToolCalls, timeoutMs);
    }

    public ProfileEvidenceBundle collect() {
        AgentRunBudget run = new AgentRunBudget(budget);
        var reading = run.call(readingTool, QUERY);
        var books = run.call(bookTool, QUERY);
        var notes = run.call(noteTool, QUERY);
        var echoes = run.call(echoTool, QUERY);
        return new ProfileEvidenceBundle(reading, books, notes, echoes);
    }
}
