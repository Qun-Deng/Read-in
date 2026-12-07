package com.readingagent.modules.assistant.agent;

import com.readingagent.modules.agent.budget.AgentBudgetExceededException;
import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.AssistantPlan;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.LibraryPassageSearchTool;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * One bounded agent run: the planner picks read-only tools, they run within the budget, and the
 * evidence is labelled for citation. A budget overrun ends gathering early instead of failing.
 */
@Service
public class AssistantSkill {
    static final int NOTE_LIMIT = 6;
    static final int PASSAGE_LIMIT = 5;
    static final int MAX_EVIDENCE = 14;
    private static final Logger log = LoggerFactory.getLogger(AssistantSkill.class);

    public record Gathered(AssistantContext context, boolean proposeReplan, int toolCalls) {
    }

    private final AssistantPlanner planner;
    private final LibraryNoteSearchTool noteSearch;
    private final LibraryPassageSearchTool passageSearch;
    private final ReadingOverviewTool overview;
    private final ConceptGraphTool conceptGraph;
    private final AgentBudgetSpec budget;

    public AssistantSkill(
            AssistantPlanner planner,
            LibraryNoteSearchTool noteSearch,
            LibraryPassageSearchTool passageSearch,
            ReadingOverviewTool overview,
            ConceptGraphTool conceptGraph,
            @Value("${assistant.agent.max-steps:6}") int maxSteps,
            @Value("${assistant.agent.max-tool-calls:4}") int maxToolCalls,
            @Value("${assistant.agent.timeout-ms:30000}") long timeoutMs) {
        this.planner = planner;
        this.noteSearch = noteSearch;
        this.passageSearch = passageSearch;
        this.overview = overview;
        this.conceptGraph = conceptGraph;
        this.budget = new AgentBudgetSpec(maxSteps, maxToolCalls, timeoutMs);
    }

    public Gathered gather(String question, List<HistoryMessage> history, ZoneId zone) {
        AgentRunBudget run = new AgentRunBudget(budget);
        run.step();
        AssistantPlan plan = planner.plan(question, history);
        List<AssistantPlan.ToolRequest> requests = plan.tools() == null ? List.of() : plan.tools().stream()
                .filter(request -> request != null && request.name() != null)
                .distinct()
                .toList();
        List<ToolResult> results = new ArrayList<>();
        try {
            for (AssistantPlan.ToolRequest request : requests) {
                String query = request.query() == null || request.query().isBlank() ? question : request.query();
                results.add(switch (request.name()) {
                    case SEARCH_NOTES -> run.call(noteSearch, new LibraryNoteSearchTool.Input(query, NOTE_LIMIT));
                    case SEARCH_PASSAGES -> run.call(passageSearch, new LibraryPassageSearchTool.Input(query, PASSAGE_LIMIT));
                    case READING_OVERVIEW -> run.call(overview, zone);
                    case CONCEPT_GRAPH -> run.call(conceptGraph, new ConceptGraphTool.Input(request.concept()));
                });
            }
        } catch (AgentBudgetExceededException exception) {
            log.info("Assistant stopped gathering early: {}", exception.getMessage());
        }
        // Count what ran: the budget counts a refused call before refusing it.
        return new Gathered(AssistantSkillLabels.label(results), plan.proposeReplan(), results.size());
    }
}
