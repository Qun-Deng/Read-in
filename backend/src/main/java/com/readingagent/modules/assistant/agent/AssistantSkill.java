package com.readingagent.modules.assistant.agent;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.budget.AgentBudgetExceededException;
import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.agent.graph.AgentStateGraph;
import com.readingagent.modules.agent.graph.StepListener;
import com.readingagent.modules.agent.graph.StepTrace;
import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.AssistantMode;
import com.readingagent.modules.assistant.model.AssistantPlan;
import com.readingagent.modules.assistant.model.AssistantPlan.ToolName;
import com.readingagent.modules.assistant.model.AssistantPlan.ToolRequest;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.assistant.tool.ConceptGraphTool;
import com.readingagent.modules.assistant.tool.LibraryNoteSearchTool;
import com.readingagent.modules.assistant.tool.LibraryPassageSearchTool;
import com.readingagent.modules.assistant.tool.ReadingOverviewTool;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.profile.advisor.UserProfileAdvisor;
import com.readingagent.modules.profile.advisor.UserProfileContext;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * StateGraph-orchestrated bounded agent loop for 伴读助手:
 * load_memory_profile → plan_and_route → execute_tools (parallel virtual threads)
 * → reflect_and_refine (bounded conditional re-query loop) → finalize_context.
 *
 * @deprecated Frozen for the legacy assistant stream. New tasks belong in the reading agent.
 */
@Deprecated
@Service
public class AssistantSkill {
    static final int NOTE_LIMIT = 6;
    static final int PASSAGE_LIMIT = 5;
    static final int MAX_EVIDENCE = 14;
    public static final String NODE_LOAD_MEMORY_PROFILE = "load_memory_profile";
    public static final String NODE_PLAN_AND_ROUTE = "plan_and_route";
    public static final String NODE_EXECUTE_TOOLS = "execute_tools";
    public static final String NODE_REFLECT_AND_REFINE = "reflect_and_refine";
    public static final String NODE_FINALIZE_CONTEXT = "finalize_context";
    private static final Logger log = LoggerFactory.getLogger(AssistantSkill.class);

    public record Gathered(
            AssistantContext context,
            boolean proposeReplan,
            int toolCalls,
            int reflectionRounds,
            AssistantMode mode,
            List<StepTrace> steps) {

        public Gathered(AssistantContext context, boolean proposeReplan, int toolCalls) {
            this(context, proposeReplan, toolCalls, 0, AssistantMode.FACT_QA, List.of());
        }
    }

    private final AssistantPlanner planner;
    private final LibraryNoteSearchTool noteSearch;
    private final LibraryPassageSearchTool passageSearch;
    private final ReadingOverviewTool overview;
    private final ConceptGraphTool conceptGraph;
    private final Optional<UserProfileAdvisor> profileAdvisor;
    private final Optional<MemoryService> memoryService;
    private final AgentBudgetSpec budget;
    private final int maxReflectionRounds;
    private final AgentStateGraph<GatherState> graph;

    public AssistantSkill(
            AssistantPlanner planner,
            LibraryNoteSearchTool noteSearch,
            LibraryPassageSearchTool passageSearch,
            ReadingOverviewTool overview,
            ConceptGraphTool conceptGraph,
            int maxSteps,
            int maxToolCalls,
            long timeoutMs) {
        this(planner, noteSearch, passageSearch, overview, conceptGraph,
                Optional.empty(), Optional.empty(), maxSteps, maxToolCalls, timeoutMs, 1);
    }

    @Autowired
    public AssistantSkill(
            AssistantPlanner planner,
            LibraryNoteSearchTool noteSearch,
            LibraryPassageSearchTool passageSearch,
            ReadingOverviewTool overview,
            ConceptGraphTool conceptGraph,
            Optional<UserProfileAdvisor> profileAdvisor,
            Optional<MemoryService> memoryService,
            @Value("${assistant.agent.max-steps:6}") int maxSteps,
            @Value("${assistant.agent.max-tool-calls:4}") int maxToolCalls,
            @Value("${assistant.agent.timeout-ms:30000}") long timeoutMs,
            @Value("${assistant.agent.max-reflection-rounds:1}") int maxReflectionRounds) {
        this.planner = planner;
        this.noteSearch = noteSearch;
        this.passageSearch = passageSearch;
        this.overview = overview;
        this.conceptGraph = conceptGraph;
        this.profileAdvisor = profileAdvisor == null ? Optional.empty() : profileAdvisor;
        this.memoryService = memoryService == null ? Optional.empty() : memoryService;
        this.budget = new AgentBudgetSpec(maxSteps, maxToolCalls, timeoutMs);
        this.maxReflectionRounds = Math.max(0, Math.min(maxReflectionRounds, 2));
        this.graph = buildGraph();
    }

    public Gathered gather(String question, List<HistoryMessage> history, ZoneId zone) {
        return gather(UserContext.getUserId(), null, question, history, zone, AssistantMode.AUTO, StepListener.noop());
    }

    public Gathered gather(
            Long userId,
            Long sessionId,
            String question,
            List<HistoryMessage> history,
            ZoneId zone,
            AssistantMode requestedMode,
            StepListener listener) {
        GatherState state = new GatherState(
                userId,
                sessionId,
                question,
                history == null ? List.of() : history,
                zone,
                requestedMode == null ? AssistantMode.AUTO : requestedMode,
                new AgentRunBudget(budget));
        AgentStateGraph.ExecutionResult<GatherState> result = graph.run(state, listener);
        return new Gathered(
                state.finalContext,
                state.proposeReplan,
                state.executedToolCalls,
                state.reflectionRounds,
                state.resolvedMode,
                result.steps());
    }

    private AgentStateGraph<GatherState> buildGraph() {
        return AgentStateGraph.<GatherState>builder()
                .node(NODE_LOAD_MEMORY_PROFILE, this::loadMemoryAndProfile)
                .node(NODE_PLAN_AND_ROUTE, this::planAndRoute)
                .node(NODE_EXECUTE_TOOLS, this::executeToolsInParallel)
                .node(NODE_REFLECT_AND_REFINE, this::reflectAndRefine)
                .node(NODE_FINALIZE_CONTEXT, this::finalizeContext)
                .entry(NODE_LOAD_MEMORY_PROFILE)
                .edge(NODE_LOAD_MEMORY_PROFILE, NODE_PLAN_AND_ROUTE)
                .conditionalEdge(NODE_PLAN_AND_ROUTE, state ->
                        state.pendingTools.isEmpty() ? NODE_FINALIZE_CONTEXT : NODE_EXECUTE_TOOLS)
                .edge(NODE_EXECUTE_TOOLS, NODE_REFLECT_AND_REFINE)
                .conditionalEdge(NODE_REFLECT_AND_REFINE, state ->
                        state.pendingTools.isEmpty() ? NODE_FINALIZE_CONTEXT : NODE_EXECUTE_TOOLS)
                .edge(NODE_FINALIZE_CONTEXT, AgentStateGraph.END)
                .maxTransitions(12)
                .build();
    }

    private String loadMemoryAndProfile(GatherState state) {
        if (profileAdvisor.isPresent() && state.userId != null) {
            try {
                UserProfileContext profileContext = profileAdvisor.get().advise();
                if (profileContext != null && !profileContext.includedFacets().isEmpty()) {
                    state.profileReference = profileContext.referenceData();
                    state.profileGuidance = profileContext.systemGuidance();
                }
            } catch (RuntimeException exception) {
                log.warn("Unable to load reader profile for assistant: {}", exception.getMessage());
            }
        }
        if (memoryService.isPresent() && state.userId != null && state.sessionId != null) {
            MemoryService.MemorySnapshot snapshot = memoryService.get()
                    .loadForTurn(state.userId, state.sessionId, state.question);
            state.rollingSummary = snapshot.rollingSummary();
            state.episodicMemories = snapshot.episodicMemories();
        }
        int memories = state.episodicMemories.size();
        boolean hasProfile = state.profileReference != null && !state.profileReference().isBlank();
        if (!hasProfile && memories == 0 && state.rollingSummary == null) {
            return "直接进入检索规划";
        }
        return "已加载阅读画像%s，召回 %d 条情景记忆".formatted(hasProfile ? "" : "（空）", memories);
    }

    private String planAndRoute(GatherState state) {
        state.budget.step();
        AssistantPlan plan = planner.plan(state.question, state.history);
        state.proposeReplan = plan != null && plan.proposeReplan();
        List<ToolRequest> requests = plan == null || plan.tools() == null
                ? List.of()
                : plan.tools().stream()
                        .filter(req -> req != null && req.name() != null)
                        .distinct()
                        .toList();
        state.resolvedMode = AssistantMode.resolve(state.requestedMode, plan, state.question);
        state.initialTools = requests;
        state.pendingTools = requests;
        if (requests.isEmpty()) {
            return "模式「%s」，无需调用外部工具".formatted(state.resolvedMode.displayLabel());
        }
        return "模式「%s」，规划 %d 项并行检索".formatted(state.resolvedMode.displayLabel(), requests.size());
    }

    private String executeToolsInParallel(GatherState state) {
        List<ToolRequest> batch = state.pendingTools;
        state.pendingTools = List.of();
        if (batch.isEmpty()) {
            return "无待执行工具";
        }
        int roundNumber = state.reflectionRounds + 1;
        List<ToolResult> batchResults = runBatchOnVirtualThreads(state, batch);
        for (ToolRequest req : batch) {
            state.usedTools.add(req.name());
        }
        state.results.addAll(batchResults);
        state.executedToolCalls += batchResults.size();
        int evidenceCount = state.results.stream().mapToInt(r -> r.evidence().size()).sum();
        return "第 %d 轮并行执行 %d 项工具，累计命中 %d 条素材".formatted(
                roundNumber, batchResults.size(), evidenceCount);
    }

    private List<ToolResult> runBatchOnVirtualThreads(GatherState state, List<ToolRequest> batch) {
        if (batch.size() == 1) {
            ToolResult single = executeSingleTool(state, batch.getFirst());
            return single == null ? List.of() : List.of(single);
        }
        try (ExecutorService virtualExecutor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ToolResult>> futures = new ArrayList<>(batch.size());
            for (ToolRequest request : batch) {
                futures.add(virtualExecutor.submit(() -> executeSingleTool(state, request)));
            }
            List<ToolResult> collected = new ArrayList<>(batch.size());
            for (Future<ToolResult> future : futures) {
                try {
                    ToolResult result = future.get();
                    if (result != null) {
                        collected.add(result);
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("Interrupted while running assistant tools", interrupted);
                } catch (ExecutionException execution) {
                    Throwable cause = execution.getCause();
                    if (cause instanceof RuntimeException runtime) {
                        throw runtime;
                    }
                    throw new IllegalStateException("Assistant tool execution failed", cause);
                }
            }
            return collected;
        }
    }

    private ToolResult executeSingleTool(GatherState state, ToolRequest request) {
        boolean boundUser = state.userId != null;
        Long previousUser = UserContext.getUserId();
        if (boundUser) {
            UserContext.setUserId(state.userId);
        }
        try {
            String query = request.query() == null || request.query().isBlank() ? state.question : request.query();
            return switch (request.name()) {
                case SEARCH_NOTES -> state.budget.call(noteSearch, new LibraryNoteSearchTool.Input(query, NOTE_LIMIT));
                case SEARCH_PASSAGES -> state.budget.call(passageSearch, new LibraryPassageSearchTool.Input(query, PASSAGE_LIMIT));
                case READING_OVERVIEW -> state.budget.call(overview, state.zone);
                case CONCEPT_GRAPH -> state.budget.call(conceptGraph, new ConceptGraphTool.Input(request.concept()));
            };
        } catch (AgentBudgetExceededException exception) {
            log.info("Assistant stopped gathering early: {}", exception.getMessage());
            return null;
        } catch (RuntimeException exception) {
            log.warn("Assistant tool {} degraded cleanly: {}", request.name(), exception.getClass().getSimpleName());
            return ToolResult.empty();
        } finally {
            if (boundUser) {
                if (previousUser != null) {
                    UserContext.setUserId(previousUser);
                } else {
                    UserContext.clear();
                }
            }
        }
    }

    private String reflectAndRefine(GatherState state) {
        if (state.reflectionRounds >= maxReflectionRounds
                || state.initialTools.isEmpty()
                || state.resolvedMode == AssistantMode.PLAN_COACH
                || !state.budget.hasRemainingToolBudget()) {
            return "检索完成，准备整理证据";
        }
        List<EvidenceItem> gathered = state.results.stream()
                .flatMap(r -> r.evidence().stream())
                .toList();
        boolean searchedContent = state.usedTools.contains(ToolName.SEARCH_NOTES)
                || state.usedTools.contains(ToolName.SEARCH_PASSAGES)
                || state.usedTools.contains(ToolName.CONCEPT_GRAPH);
        long distinctBooks = gathered.stream()
                .map(EvidenceItem::bookId)
                .filter(Objects::nonNull)
                .distinct()
                .count();

        boolean zeroEvidence = searchedContent && gathered.isEmpty();
        boolean thinSynthesis = state.resolvedMode == AssistantMode.IDEA_SYNTHESIS && distinctBooks < 2;
        if (!zeroEvidence && !thinSynthesis) {
            return "证据覆盖充分（%d 本书，%d 条素材），进入回答阶段".formatted(distinctBooks, gathered.size());
        }

        List<ToolRequest> followUp = buildReflectionRequests(state);
        if (followUp.isEmpty()) {
            return "已覆盖可用检索通道，进入回答阶段";
        }
        state.reflectionRounds++;
        state.pendingTools = followUp;
        return "首轮素材偏薄（%d 条），触发反思补查（%d 项补充工具）".formatted(gathered.size(), followUp.size());
    }

    private List<ToolRequest> buildReflectionRequests(GatherState state) {
        String primaryQuery = state.initialTools.stream()
                .map(ToolRequest::query)
                .filter(q -> q != null && !q.isBlank())
                .findFirst()
                .orElse(state.question);
        List<ToolRequest> followUp = new ArrayList<>();
        if (!state.usedTools.contains(ToolName.CONCEPT_GRAPH)) {
            String conceptHint = primaryQuery != null && primaryQuery.length() <= 12 ? primaryQuery : null;
            followUp.add(new ToolRequest(ToolName.CONCEPT_GRAPH, null, conceptHint));
        }
        if (!state.usedTools.contains(ToolName.SEARCH_PASSAGES)) {
            followUp.add(new ToolRequest(ToolName.SEARCH_PASSAGES, primaryQuery, null));
        }
        if (followUp.isEmpty() && !state.usedTools.contains(ToolName.SEARCH_NOTES)) {
            followUp.add(new ToolRequest(ToolName.SEARCH_NOTES, primaryQuery, null));
        }
        return followUp.size() > 2 ? followUp.subList(0, 2) : followUp;
    }

    private String finalizeContext(GatherState state) {
        AssistantContext labeled = AssistantSkillLabels.label(state.results);
        state.finalContext = new AssistantContext(
                labeled.evidence(),
                labeled.facts(),
                state.profileReference,
                state.profileGuidance,
                state.rollingSummary,
                state.episodicMemories,
                state.resolvedMode);
        return "整理 %d 条可引用依据与 %d 条阅读事实".formatted(
                state.finalContext.evidence().size(),
                state.finalContext.facts().size());
    }

    private static final class GatherState {
        final Long userId;
        final Long sessionId;
        final String question;
        final List<HistoryMessage> history;
        final ZoneId zone;
        final AssistantMode requestedMode;
        final AgentRunBudget budget;
        final Set<ToolName> usedTools = EnumSet.noneOf(ToolName.class);
        final List<ToolResult> results = new ArrayList<>();

        AssistantMode resolvedMode = AssistantMode.FACT_QA;
        boolean proposeReplan;
        List<ToolRequest> initialTools = List.of();
        List<ToolRequest> pendingTools = List.of();
        int executedToolCalls;
        int reflectionRounds;

        String profileReference;
        String profileGuidance;
        String rollingSummary;
        List<String> episodicMemories = List.of();
        AssistantContext finalContext = new AssistantContext(List.of(), List.of());

        GatherState(
                Long userId,
                Long sessionId,
                String question,
                List<HistoryMessage> history,
                ZoneId zone,
                AssistantMode requestedMode,
                AgentRunBudget budget) {
            this.userId = userId;
            this.sessionId = sessionId;
            this.question = question;
            this.history = history;
            this.zone = zone;
            this.requestedMode = requestedMode;
            this.budget = budget;
        }

        String profileReference() {
            return profileReference;
        }
    }
}
