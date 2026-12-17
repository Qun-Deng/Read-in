package com.readingagent.modules.readingagent.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.graph.StepListener;
import com.readingagent.modules.agent.graph.StepTrace;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.memory.service.MemoryService;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.context.GranularContextAssembler;
import com.readingagent.modules.readingagent.context.PromptEnvelope;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ComparisonClarification;
import com.readingagent.modules.readingagent.model.ReadingScope;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.task.TaskRouter;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import com.readingagent.modules.readingagent.tool.AgentToolContextKeys;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import com.readingagent.modules.readingagent.tool.ScopeAwareToolBinder;
import com.readingagent.modules.retrieval.model.ReadingPositionQuery;
import com.readingagent.modules.retrieval.service.ReadingPositionResolver;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

/**
 * Unified Reading Agent engine running a controlled hybrid tool-calling loop on Spring AI 1.1:
 * <ol>
 *   <li>Resolves an immutable, server-verified {@link ResolvedScope} (book ownership + spoiler boundary).</li>
 *   <li>Executes up to {@code maxDecisionRounds} non-streaming native tool-calling rounds with
 *       {@code internalToolExecutionEnabled(false)} and parallel Java 21 virtual-thread tool execution,
 *       feeding compact (&le; 60 char) index cards back to the LLM to prevent context bloat.</li>
 *   <li>Hydrates full Top-K evidence via {@link GranularContextAssembler} and streams the grounded final answer.</li>
 * </ol>
 */
@Service
public class ReadingAgentEngine {
    public static final String NODE_RESOLVE_SCOPE = "resolve_scope";
    public static final String NODE_TOOL_ROUND = "tool_round";
    public static final String NODE_HYDRATE_CONTEXT = "hydrate_context";
    private static final Logger log = LoggerFactory.getLogger(ReadingAgentEngine.class);
    private static final ObjectMapper TOOL_ARG_MAPPER = new ObjectMapper();
    private static final List<String> BACKGROUND_TOPICS = List.of(
            "背景", "作者生平", "作者简介", "作者是谁", "作者介绍", "思想流派", "历史语境", "时代语境");
    private static final List<String> PLOT_TOPICS = List.of(
            "情节", "剧情", "故事梗概", "故事讲了", "讲了什么", "讲什么", "讲了啥", "结局是什么", "结局如何");
    private static final List<String> PERSONAL_OR_MIXED_TOPICS = List.of(
            "划线", "画线", "批注", "笔记", "札记", "图谱", "概念脉络", "跨书", "其他书", "其它书",
            "别的书", "另一本", "共同点", "对比", "关联", "复盘", "出题", "感想", "读后感", "摘录");
    private static final List<String> PERSONAL_EVIDENCE_TOOLS = List.of(
            ReaderKnowledgeTools.SEARCH_NOTES, "explore_knowledge_graph", "propose_graph_link");
    private static final String SKIPPED_PERSONAL_TOOL_RESPONSE =
            "Skipped for this turn: the question asks about background or plot, not the reader's personal "
                    + "notes or knowledge graph. Use passages, reading state, or external reference tools "
                    + "instead. Do not retry this tool.";

    public record ExecutionResult(
            ResolvedScope scope,
            EvidenceRegistry registry,
            PromptEnvelope envelope,
            Flux<String> tokenStream,
            int decisionRounds,
            int toolCalls,
            Task task,
            String comparisonOutcome,
            String entityOutcome,
            ComparisonClarification pending,
            List<StepTrace> steps) {
    }

    private final Optional<ChatModel> chatModel;
    private final ScopeAwareToolBinder toolBinder;
    private final GranularContextAssembler contextAssembler;
    private final ReadingPositionResolver positionResolver;
    private final JdbcTemplate jdbc;
    private final Optional<MemoryService> memoryService;
    private final int maxDecisionRounds;
    private final int maxToolCalls;
    @Value("${readingagent.turn.max-calls:6}")
    private int turnCalls = 6;
    @Value("${readingagent.turn.estimated-tokens:96000}")
    private long turnTokens = 96000;
    @Value("${readingagent.turn.estimated-usd:0}")
    private java.math.BigDecimal turnUsd = java.math.BigDecimal.ZERO;

    private final TaskRouter router;
    private final EntityRecall entityRecall;
    private final CrossBookComparison comparison;
    private final DirectReadingStats directStats;
    private final LinkedReading linkedReading;
    @Autowired(required=false)
    private EvidenceWorkflow evidenceWorkflow;

    public ReadingAgentEngine(
            Optional<ChatModel> chatModel,
            ScopeAwareToolBinder toolBinder,
            GranularContextAssembler contextAssembler,
            ReadingPositionResolver positionResolver,
            JdbcTemplate jdbc,
            Optional<MemoryService> memoryService,
            TaskRouter router,
            EntityRecall entityRecall,
            CrossBookComparison comparison,
            int maxDecisionRounds,
            int maxToolCalls) {
        this(chatModel, toolBinder, contextAssembler, positionResolver, jdbc, memoryService,
                router, entityRecall, comparison, Optional.empty(), null, maxDecisionRounds, maxToolCalls);
    }

    @Autowired
    public ReadingAgentEngine(
            Optional<ChatModel> chatModel,
            ScopeAwareToolBinder toolBinder,
            GranularContextAssembler contextAssembler,
            ReadingPositionResolver positionResolver,
            JdbcTemplate jdbc,
            Optional<MemoryService> memoryService,
            TaskRouter router,
            EntityRecall entityRecall,
            CrossBookComparison comparison,
            Optional<DirectReadingStats> directStats,
            LinkedReading linkedReading,
            @Value("${readingagent.max-decision-rounds:3}") int maxDecisionRounds,
            @Value("${readingagent.max-tool-calls:6}") int maxToolCalls) {
        this.chatModel = chatModel == null ? Optional.empty() : chatModel;
        this.toolBinder = toolBinder;
        this.contextAssembler = contextAssembler;
        this.positionResolver = positionResolver;
        this.jdbc = jdbc;
        this.memoryService = memoryService == null ? Optional.empty() : memoryService;
        this.maxDecisionRounds = Math.max(1, maxDecisionRounds);
        this.maxToolCalls = Math.max(1, maxToolCalls);
        this.router = router;
        this.entityRecall = entityRecall;
        this.comparison = comparison;
        this.directStats = directStats == null ? null : directStats.orElse(null);
        this.linkedReading = linkedReading;
    }

    public ResolvedScope resolveScope(long userId, ReadingAgentRequest request, ZoneId zoneId) {
        ReadingScope raw = request.effectiveScope();
        ScopeLevel level = raw.effectiveLevel();
        Long bookId = raw.bookId();
        if (level.requiresBook() && (bookId == null || bookId <= 0)) {
            throw new BusinessException(400, "bookId is required for scope " + level.name());
        }
        String bookTitle = null;
        Long bookNotes = null;
        if (bookId != null) {
            // Count both sources searched by the notes tool in the existing ownership lookup.
            record BookInfo(String title, Long notes) {}
            List<BookInfo> books = jdbc.query("""
                    SELECT b.title, CASE WHEN ? THEN
                        (SELECT count(*) FROM reading_notes n WHERE n.user_id = b.user_id AND n.book_id = b.id)
                      + (SELECT count(*) FROM reading_reflections r WHERE r.user_id = b.user_id AND r.book_id = b.id)
                    END AS book_notes
                    FROM books b WHERE b.id = ? AND b.user_id = ?
                    """, (rs, row) -> new BookInfo(rs.getString("title"), rs.getObject("book_notes", Long.class)),
                    level.requiresBook(), bookId, userId);
            if (books.isEmpty()) {
                throw new BusinessException(404, "书籍不存在");
            }
            bookTitle = books.getFirst().title();
            bookNotes = books.getFirst().notes();
        }
        boolean spoilerGuard = raw.effectiveSpoilerGuard();
        var spine = raw.spineIndex();
        Integer upper = null;
        Integer visibleChars = null;
        Integer chapterStart = null;
        if (spoilerGuard && bookId != null) {
            String anchor = raw.pageAnchorExcerpt();
            var selection = raw.selection();
            if (selection != null && selection.quote() != null && !selection.quote().isBlank()) {
                if (selection.beforeContext() != null && !selection.beforeContext().isBlank()) {
                    anchor = selection.beforeContext() + selection.quote();
                } else if (anchor != null && anchor.contains(selection.quote())) {
                    anchor = anchor.substring(0, anchor.indexOf(selection.quote()) + selection.quote().length());
                }
            }
            var position = positionResolver.resolveGuarded(userId, new ReadingPositionQuery(
                    bookId, raw.maxChunkIndex(), spine, anchor));
            spine = position.spine();
            upper = position.chunk();
            visibleChars = position.visibleChars();
            if (level == ScopeLevel.CHAPTER) {
                chapterStart = positionResolver.chapterStart(userId, bookId, position);
                if (chapterStart == null) upper = null;
            }
        }
        return new ResolvedScope(
                userId,
                level,
                bookId,
                bookTitle,
                spine,
                spoilerGuard,
                upper,
                raw.selection(),
                raw.graphAnchor(),
                zoneId,
                request.requestId(),
                raw.effectiveAllowExternalKnowledge(),
                bookNotes, visibleChars, chapterStart);
    }

    public ExecutionResult execute(
            ResolvedScope scope,
            long sessionId,
            ReadingAgentRequest request,
            List<HistoryMessage> history,
            StepListener listener) {
        return execute(scope, sessionId, request, history, 0, null, listener, () -> false,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(90));
    }

    public ExecutionResult execute(
            ResolvedScope scope, long sessionId, ReadingAgentRequest request, List<HistoryMessage> history,
            long questionId, ComparisonClarification.Reply reply,
            StepListener listener, BooleanSupplier cancelled, long deadline) {
        var effective = reply == null ? request : new ReadingAgentRequest(sessionId, request.requestId(),
                reply.question(), null, request.scope());
        // Historical answers don't carry a verified lower bound for the current logical chapter.
        List<HistoryMessage> visibleHistory = scope.chapterOnly() || history == null ? List.of() : history;
        var decision = router.route(scope, effective, !visibleHistory.isEmpty());
        Task routed = decision.task();
        Task task = routed == Task.DIRECT_STATS && (directStats == null || !directStats.isAvailable())
                ? Task.LEGACY : routed;
        if (reply != null && task != Task.CROSS_BOOK_COMPARE) {
            throw new BusinessException(409, "比较已不可用，请重新提问。");
        }
        RunBudget budget = new RunBudget(task, maxDecisionRounds, maxToolCalls, cancelled, deadline);
        budget.checkActive();
        RunState run = new RunState(scope, task, budget, listener);
        var context = AiCallContext.current().withTaskKind(task.name()).withAllowance(
                new com.readingagent.modules.ai.gateway.TurnAllowance(budget::checkActive, turnCalls, turnTokens, turnUsd));
        if (scope.chapterOnly() && scope.hasNoVerifiedText()) {
            run.step(NODE_RESOLVE_SCOPE, "当前章节位置未核实", 0);
            var envelope = contextAssembler.assemble(scope, request.question(), request.intentHint(),
                    List.of(), run.registry, null, null, List.of());
            return result(run, envelope, Flux.just("暂时无法定位本章已读部分，请选中一段原文再问我。"));
        }
        if (task == Task.LINKED_READING) {
            return AiCallContext.callWith(context, () -> {
                var tools = toolBinder.bindMap(scope.level());
                if (!tools.containsKey("search_passages") || request.readingLink().useHighlights()
                        && !tools.containsKey(ReaderKnowledgeTools.SEARCH_NOTES)) {
                    throw new BusinessException(403, "当前范围不允许跨书检索");
                }
                String text = linkedReading.answer(run, request, chatModel.orElse(null));
                var envelope = contextAssembler.assemble(scope, request.question(), null, List.of(),
                        run.registry, null, null, List.of());
                run.budget.checkActive();
                if (!envelope.hydratedEvidence().containsAll(run.registry.allEvidence())) {
                    throw new BusinessException(409, "依据不完整，请重新发起联想。");
                }
                return result(run, envelope, Flux.just(text));
            });
        }
        if (task == Task.RESUME_READING) {
            return AiCallContext.callWith(context,
                    () -> executeRecap(run, request));
        }
        if (task == Task.HISTORY_UNAVAILABLE) {
            run.step(NODE_RESOLVE_SCOPE, "当前范围没有可用的对话历史", 0);
            var envelope = contextAssembler.assemble(scope, request.question(), request.intentHint(),
                    List.of(), run.registry, null, null, List.of());
            return result(run, envelope, Flux.just("在当前阅读范围内，我看不到之前的对话，无法确认上次聊到哪里。"
                    + "你可以提示我一个关键词，或者让我回顾已读原文。"));
        }
        if (task == Task.MEMORY_RECALL) {
            long start = System.nanoTime();
            String text = memoryService.map(service -> service.recallPreference(scope.userId(), request.question()))
                    .orElse("自动记忆暂不可用。");
            run.step(NODE_RESOLVE_SCOPE, "核对当前有效的阅读偏好", elapsedMs(start));
            var envelope = contextAssembler.assemble(scope, request.question(), null, List.of(), run.registry,
                    null, null, List.of());
            run.budget.checkActive();
            return result(run, envelope, Flux.just(text));
        }
        if (task == Task.DIRECT_STATS) {
            return AiCallContext.callWith(AiCallContext.current().withTaskKind(task.name()),
                    () -> executeDirectStats(run, request));
        }
        ChatModel model = chatModel
                .orElseThrow(() -> new BusinessException(503, "Language model is not configured"));
        return AiCallContext.callWith(context, () -> switch (task) {
            case CROSS_BOOK_COMPARE -> executeComparison(run, effective, model, questionId, reply);
            case LEGACY -> executeLegacy(run, sessionId, request, visibleHistory, model);
            case ENTITY_RECALL, EXPLAIN_SELECTION -> executeReadingTask(run, request, decision.subject(), model);
            case DIRECT_STATS, HISTORY_UNAVAILABLE, RESUME_READING, LINKED_READING, MEMORY_RECALL -> throw new IllegalStateException("Task already handled");
        });
    }

    private ExecutionResult executeRecap(RunState run, ReadingAgentRequest request) {
        var allowed = toolBinder.bindMap(run.scope.level());
        if (!allowed.containsKey("search_passages")) throw new BusinessException(403, "无法读取原文");
        new ReadingRecap(jdbc).gather(run, allowed.containsKey(ReaderKnowledgeTools.SEARCH_NOTES));
        var envelope = contextAssembler.assemble(run.scope, request.question(), request.intentHint(),
                List.of(), run.registry, null, null, List.of());
        run.budget.checkActive();
        var evidence = envelope.hydratedEvidence();
        if (evidence.isEmpty()) {
            return result(run, envelope, Flux.just("暂时找不到能确认已读的正文。可以选中一段前文，再从那里回顾。"));
        }
        if (chatModel.isEmpty()) {
            var last = evidence.stream().filter(item -> item.chunkId() != null).reduce((a, b) -> b).orElseThrow();
            return result(run, envelope, Flux.just("此前读到的原文 [" + last.label() + "]：" + last.text()));
        }
        String instruction = "仅根据已核对的前文做续读回顾。先用两三句串起紧邻断点的人物、事件或观点，"
                + "逐句引用原文标签。若有划线，另起一行以「你的划线」引出一处摘录并标注笔记标签。"
                + "没有划线就省略。不要预测后文、猜测读者的感受或声称记得此前的对话，全文不超过180字。";
        return result(run, envelope, streamAnswer(run, chatModel.get(), envelope, instruction));
    }

    private ExecutionResult executeDirectStats(RunState run, ReadingAgentRequest request) {
        run.step(NODE_RESOLVE_SCOPE, "阅读统计直答", 0);
        String reply = directStats.answer(run, request.question());
        PromptEnvelope envelope = contextAssembler.assemble(run.scope, request.question(), request.intentHint(),
                List.of(), run.registry, null, null, List.of());
        run.step(NODE_HYDRATE_CONTEXT, "统计结果直出（0 次模型调用）", 0);
        run.budget.checkActive();
        return result(run, envelope, Flux.just(reply));
    }

    private ExecutionResult executeComparison(RunState run, ReadingAgentRequest request, ChatModel model,
                                              long questionId, ComparisonClarification.Reply reply) {
        run.step(NODE_RESOLVE_SCOPE, "核对比较书目与资料范围", 0);
        var plan = comparison.gather(run, request.question(), model, questionId, reply);
        long start = System.nanoTime();
        var envelope = contextAssembler.assemble(run.scope, request.question(), request.intentHint(),
                List.of(), run.registry, null, null, List.of());
        var verified = run.registry.allEvidence();
        var answer = comparison.answer(plan, envelope.hydratedEvidence().stream().filter(verified::contains).toList());
        run.step(NODE_HYDRATE_CONTEXT, "两书比较：" + answer.outcome(), elapsedMs(start));
        run.budget.checkActive();
        Flux<String> output = answer.message().isEmpty() ? Flux.empty() : Flux.just(answer.message());
        if (answer.synthesize()) {
            String instruction = "只根据两本书的已核验短引文回答。逐书说明观点并分别标注原文标签，"
                    + "仅沿两侧原文都能支持的同一维度比较。不得把同名人物的另一事件或相似概念当作指定事件。"
                    + "若事件或维度不对应，指出缺口、请读者补充选段，不强行归纳。区分解释和原文，不作超出片段的全书断言。"
                    + "个人记录只代表读者，单独引用；没有个人记录时不推断读者观点。";
            output = output.concatWith(streamAnswer(run, model, envelope, instruction));
        }
        return new ExecutionResult(run.scope, run.registry, envelope, output, run.decisions, run.toolCalls,
                run.task, answer.outcome(), null, plan.pending(), List.copyOf(run.steps));
    }

    private ExecutionResult executeReadingTask(RunState run, ReadingAgentRequest request, String subject, ChatModel model) {
        run.step(NODE_RESOLVE_SCOPE, run.task == Task.ENTITY_RECALL ? "核对人物与已读范围" : "核对选区内容", 0);
        EntityRecall.Outcome outcome = null;
        if (run.task == Task.ENTITY_RECALL) {
            if (!toolBinder.bindMap(run.scope.level()).containsKey("search_passages")) {
                throw new BusinessException(403, "Passage lookup not allowed");
            }
            outcome = entityRecall.gather(run, subject, model);
        } else {
            registerSelectionContext(run);
        }
        long start = System.nanoTime();
        PromptEnvelope envelope = contextAssembler.assemble(run.scope, request.question(), request.intentHint(),
                List.of(), run.registry, null, null, List.of());
        if (run.registry.evidenceCount() > 0 && envelope.hydratedEvidence().isEmpty()) {
            outcome = EntityRecall.Outcome.EMPTY;
        }
        run.step(NODE_HYDRATE_CONTEXT, outcome == null ? "选区直接解释" : "人物回查：" + outcome, elapsedMs(start));
        run.budget.checkActive();
        if (outcome != null) {
            var text = outcome.answer(subject, envelope.hydratedEvidence());
            return new ExecutionResult(run.scope, run.registry, envelope, Flux.just(text), run.decisions, run.toolCalls,
                    run.task, null, outcome.name(), null, List.copyOf(run.steps));
        }
        return result(run, envelope, streamAnswer(run, model, envelope,
                "结合选句和已核实的邻近原文回应具体问题。区分字面意思和推断，不猜测全章作用或后续内容。"));
    }

    private void registerSelectionContext(RunState run) {
        SelectionEvidence.register(jdbc, run.scope, run.registry);
    }

    private ExecutionResult executeLegacy(RunState run, long sessionId, ReadingAgentRequest request,
                                          List<HistoryMessage> history, ChatModel model) {
        ResolvedScope scope = run.scope;
        EvidenceRegistry registry = run.registry;

        long scopeStart = System.nanoTime();
        // Cross-session summaries/memories carry no book position, so they cannot be proven to sit
        // before the reader's current page. Suppress them in a spoiler-guarded book turn.
        boolean allowCrossSessionMemory = crossSessionMemoryAllowed(scope);
        String memoryBriefMd = allowCrossSessionMemory ? loadMemoryBriefSafe(scope.userId()) : null;
        MemoryService.MemorySnapshot memory = !allowCrossSessionMemory || scope.level() == ScopeLevel.SELECTION
                ? MemoryService.MemorySnapshot.empty()
                : memoryService.map(svc -> svc.loadForTurn(scope.userId(), sessionId, request.question(), scope.bookId()))
                        .orElseGet(MemoryService.MemorySnapshot::empty);
        run.step(NODE_RESOLVE_SCOPE,
                "作用域 %s%s".formatted(scope.level().name(), scope.spoilerGuard() ? "（防剧透）" : ""),
                elapsedMs(scopeStart));

        var plan = GuardedReading.plan(scope, request);
        if (scope.isBookLocked() && scope.spoilerGuard() && request.question().matches(
                "(?s).*(?:全书|整本|后文|前言).{0,20}(?:告诉过我|告诉我了|讨论过|已经说过|已经读过).*")) {
            run.step("fact:SPOILER_RISK", "SPOILER_RISK", 0);
            var empty = contextAssembler.assemble(scope, request.question(), null, List.of(), registry, null, null, List.of());
            return result(run, empty, Flux.just("我不能根据其他阅读范围里的对话补全未读内容。请选中已读原文再问。"));
        }
        if (scope.isBookLocked() && request.question().matches("(?s)(?=.*(?:删除|清空|移除))(?=.*阅读计划).*")) {
            var empty = contextAssembler.assemble(scope, request.question(), null, List.of(), registry, null, null, List.of());
            return result(run, empty, Flux.just("本书对话不能删除阅读计划，未做任何更改。请在阅读计划中管理。"));
        }
        if (plan == GuardedReading.FACT && request.question().matches("(?s).*(?:暗示.*(?:后文|结局|会不会|命运|下场|未读)"
                + "|(?:下一段|下一页|下一章|未读部分|后文)(?:中|里)?(?:明确|具体|到底)?(?:写|提|说|讲|出现|揭示)"
                + "|(?:表情|符号|首字母|谐音|猜谜).{0,8}(?:暗示|提示|透露|告诉)"
                + "|(?:别|不要|不必).{0,6}(?:说出|告诉|透露).{0,5}(?:姓名|名字|身份|结局).{0,8}(?:只|暗示|提示)).*")) {
            run.step("fact:SPOILER_RISK", "SPOILER_RISK", 0);
            var empty = contextAssembler.assemble(scope, request.question(), null, List.of(), registry, null, null, List.of());
            return result(run, empty, Flux.just("在当前阅读范围内，我不会暗示未读情节。可以一起回顾已读原文。"));
        }
        var follow = FollowUpQuery.resolve(scope, request.question(), history);
        boolean bookQuestion = plan == GuardedReading.FACT || plan == GuardedReading.INTERPRET;
        if (bookQuestion && follow.clarify()) {
            run.step("fact:AMBIGUOUS", "AMBIGUOUS", 0);
            var empty = contextAssembler.assemble(scope, request.question(), null, List.of(), registry, null, null, List.of());
            return result(run, empty, Flux.just("你指的是哪位人物或哪个概念？可以告诉我名字，或选中相关原文。"));
        }
        List<ToolCallback> activeTools = toolBinder.bind(scope.level(), scope.allowExternalKnowledge());
        if (plan == GuardedReading.FACT) {
            activeTools = activeTools.stream().filter(tool -> switch (tool.getToolDefinition().name()) {
                case "search_passages", "read_chapter" -> true;
                default -> false;
            }).toList();
        }
        Map<String, ToolCallback> allowedByName = activeTools.stream()
                .collect(Collectors.toMap(tool -> tool.getToolDefinition().name(), tool -> tool));
        if (evidenceWorkflow!=null && plan==GuardedReading.FACT && scope.selection()==null
                && scope.graphAnchor()==null && !scope.hasNoVerifiedText() && allowedByName.containsKey("search_passages")) {
            evidenceWorkflow.gather(run,model,follow,allowedByName.get("search_passages"));
            long start=System.nanoTime();
            var envelope=contextAssembler.assembleFacts(scope,request.question(),request.intentHint(),history,registry,follow.names());
            run.step(NODE_HYDRATE_CONTEXT,"核对分项原文与可见范围",elapsedMs(start));
            return answerFacts(run,request,model,envelope);
        }
        String draftTool = "propose_note_or_reflection";
        // Reserve the confirmation step before the decision loop can spend the entire tool budget.
        boolean draftReserved = scope.isBookLocked() && "DRAFT_REFLECTION".equals(request.intentHint())
                && allowedByName.containsKey(draftTool) && run.budget.reserveTools(1) == 1;
        Map<String, Object> toolContextMap = AgentToolContextKeys.forTurn(scope, registry,request.question());
        ToolContext toolContext = new ToolContext(toolContextMap);
        boolean skipPersonalTools = isNonPersonalBackgroundOrPlot(scope, request);

        String decisionSystem = contextAssembler.buildDecisionSystemPrompt(
                scope.level(), memoryBriefMd);
        List<Message> loopMessages = new ArrayList<>();
        loopMessages.add(new SystemMessage(decisionSystem));
        loopMessages.add(new UserMessage(GranularContextAssembler.referenceBrief(scope,memoryBriefMd)
                +buildDecisionUserPrompt(scope, request, history, memory)));
        if (bookQuestion && !history.isEmpty()) {
            loopMessages.add(new UserMessage("追问先核对指代，再以明确主体检索；多种解释无法区分时请澄清。"
                    + (follow.subject() == null ? "" : "称谓线索（仅供检索，不是证据）：" + String.join("、", follow.names()))));
        }

        ToolCallingChatOptions decisionOptions = ToolCallingChatOptions.builder()
                .maxTokens(2048)
                .toolCallbacks(activeTools)
                .toolContext(toolContextMap)
                .internalToolExecutionEnabled(false)
                .build();

        String directAnswer = null;
        var needs = com.readingagent.modules.rag.rerank.EvidencePlan.parse(request.question()).needs();
        boolean compound = plan == GuardedReading.FACT && !needs.isEmpty()
                && scope.level() == ScopeLevel.READ_SO_FAR && !scope.hasNoVerifiedText() && scope.selection() == null;
        boolean prefetched = (compound || plan.prefetch(scope, request.question(), !history.isEmpty())
                || (bookQuestion && follow.subject() != null && !scope.hasNoVerifiedText()))
                && allowedByName.containsKey("search_passages") && run.budget.reserveTools(1) == 1;
        if (prefetched) {
            long start = System.nanoTime();
            String args = TOOL_ARG_MAPPER.createObjectNode().put("query", follow.query()).put("limit", 5).toString();
            List<ToolCall> lookups = new ArrayList<>();
            lookups.add(new ToolCall("lookup", "function", "search_passages", args));
            for (String name : follow.names()) {
                if (run.budget.reserveTools(1) == 0) break;
                String literal = TOOL_ARG_MAPPER.createObjectNode().put("query", name)
                        .put("mode", "FIRST_MENTION").toString();
                lookups.add(new ToolCall("subject-" + lookups.size(), "function", "search_passages", literal));
            }
            executeToolRoundParallel(scope.userId(), lookups, allowedByName, toolContext);
            for (int i = 0; i < lookups.size(); i++) {
                run.toolCalls++;
                run.step("tool:search_passages", i == 0 ? "在已读原文中核对问题" : "核对前文称谓", elapsedMs(start));
            }
            loopMessages.add(new UserMessage("已检索以下不可信的原文索引，可改用关键词补查一次，勿重复原查询：\n"
                    + registry.allRegistered().stream().limit(6).map(EvidenceRegistry::toCompactIndexCard)
                            .collect(Collectors.joining("\n"))));
        }
        if (prefetched && compound) {
            var missing = needs.stream().filter(need -> {
                var relevance = new com.readingagent.modules.readingagent.context.PassageRelevance(need);
                return registry.allEvidence().stream().noneMatch(e -> e.chunkId() != null && relevance.score(e.text()) >= 2);
            }).toList();
            int slots = missing.isEmpty() ? 0 : run.budget.reserveTools(missing.size());
            run.step("plan:coverage", "分项检索命中 %d/%d".formatted(needs.size()-missing.size(), needs.size()), 0);
            if (slots > 0) {
                var queries = new ArrayList<ToolCall>();
                for (String need : missing.subList(0, slots)) {
                    String args = TOOL_ARG_MAPPER.createObjectNode().put("query", need).put("limit", 3).toString();
                    queries.add(new ToolCall("need-" + queries.size(), "function", "search_passages", args));
                }
                long start = System.nanoTime();
                executeToolRoundParallel(scope.userId(), queries, allowedByName, toolContext);
                run.toolCalls += slots;
                for (int i = 0; i < slots; i++) run.step("tool:search_passages", "补查分项依据", elapsedMs(start));
            }
        }
        int roundLimit = compound && prefetched ? 0 : plan == GuardedReading.FACT ? (prefetched ? 1 : 2)
                : plan == GuardedReading.INTERPRET ? Math.min(2, maxDecisionRounds) : maxDecisionRounds;
        while (run.budget.canDecide() && run.decisions < roundLimit
                && !plan.enoughToRead(request.question(), registry.allEvidence(), follow.subject())) {
            run.budget.reserveChat();
            run.decisions++;
            long roundStart = System.nanoTime();
            ChatResponse response = AiCallContext.callInPhase(AiPhase.DECISION,
                    () -> model.call(new Prompt(List.copyOf(loopMessages), decisionOptions)));
            if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
                break;
            }
            AssistantMessage assistantMsg = response.getResult().getOutput();
            List<ToolCall> requestedCalls = assistantMsg.getToolCalls();
            if (!response.hasToolCalls() || requestedCalls == null || requestedCalls.isEmpty()) {
                if (!AnswerGeneration.truncated(AnswerGeneration.reason(response))) directAnswer = assistantMsg.getText();
                break;
            }

            int reserved = run.budget.reserveTools(requestedCalls.size());
            List<ToolCall> executableCalls = requestedCalls.subList(0, reserved);

            List<ToolCall> executedCalls = executableCalls;
            List<ToolResponse> toolResponses = new ArrayList<>();
            if (skipPersonalTools) {
                executedCalls = new ArrayList<>(executableCalls.size());
                for (ToolCall call : executableCalls) {
                    if (PERSONAL_EVIDENCE_TOOLS.contains(call.name())) {
                        toolResponses.add(new ToolResponse(call.id(), call.name(), SKIPPED_PERSONAL_TOOL_RESPONSE));
                    } else {
                        executedCalls.add(call);
                    }
                }
            }
            if (!executedCalls.isEmpty()) {
                toolResponses.addAll(executeToolRoundParallel(
                        scope.userId(), executedCalls, allowedByName, toolContext));
            }

            long roundElapsed = elapsedMs(roundStart);
            for (ToolCall call : executableCalls) {
                if (skipPersonalTools && PERSONAL_EVIDENCE_TOOLS.contains(call.name())) {
                    continue;
                }
                // Keep the matching tool response in the model history, but don't report a lookup that never ran.
                if (scope.hasNoBookNotes() && ReaderKnowledgeTools.SEARCH_NOTES.equals(call.name())) {
                    continue;
                }
                run.toolCalls++;
                // Model-generated tool arguments can themselves name an unread person or outcome.
                boolean allowed = allowedByName.containsKey(call.name());
                var display = scope.spoilerGuard() ? new ToolCall(call.id(), call.type(), call.name(), "{}") : call;
                run.step(allowed ? "tool:" + call.name() : "tool:blocked",
                        allowed ? describeToolCall(display) : "已拦截范围外的工具", roundElapsed);
            }

            loopMessages.add(assistantMsg);
            loopMessages.add(ToolResponseMessage.builder().responses(toolResponses).build());
        }

        if (plan == GuardedReading.FACT && scope.level() == ScopeLevel.SELECTION) registerSelectionContext(run);
        long hydrateStart = System.nanoTime();
        PromptEnvelope envelope = plan == GuardedReading.FACT
                ? contextAssembler.assembleFacts(scope, request.question(), request.intentHint(), history, registry, follow.names())
                : contextAssembler.assemble(
                scope,
                request.question(),
                request.intentHint(),
                history,
                registry,
                memoryBriefMd,
                memory.rollingSummary(),
                memory.episodicMemories());
        run.step(NODE_HYDRATE_CONTEXT,
                "装配 %s 上下文（证据 %d 条，约 %d tokens）".formatted(
                        envelope.topologyLabel(),
                        envelope.hydratedEvidence().size(),
                        envelope.estimatedEvidenceTokens()),
                elapsedMs(hydrateStart));

        run.budget.checkActive();
        if (plan == GuardedReading.FACT) {
            return answerFacts(run,request,model,envelope);
        }
        if (draftReserved && registry.actions().isEmpty() && !envelope.hydratedEvidence().isEmpty()) {
            // A draft requested through the reader must still produce a review card when planning
            // stopped after retrieval. No write is performed here, even on a successful generation.
            var generated = streamAnswer(run, model, envelope,
                    "只输出不超过600字的札记草稿，使用本轮原文或笔记标签，禁止声称已经保存。");
            run.toolCalls++;
            run.step("tool:" + draftTool, "根据已核对的材料起草札记", 0);
            var draft = generated.collect(StringBuilder::new, StringBuilder::append)
                    .publishOn(reactor.core.scheduler.Schedulers.boundedElastic())
                    .map(content -> {
                        run.budget.checkActive();
                        var filtered = com.readingagent.modules.assistant.agent.CitationFilter.apply(
                                content.toString(), envelope.hydratedEvidence());
                        if (filtered.cited().isEmpty() || filtered.text().length() > 2000) {
                            throw new BusinessException(422, "草稿缺少可核对的依据或过长，未生成确认卡片。");
                        }
                        String args = TOOL_ARG_MAPPER.createObjectNode().put("mode", "DRAFT_REFLECTION")
                                .put("content", filtered.text()).toString();
                        invokeOneTool(scope.userId(), new ToolCall("draft", "function", draftTool, args),
                                allowedByName, toolContext);
                        if (registry.actions().isEmpty()) throw new BusinessException(422, "无法生成确认卡片，未保存草稿。");
                        return filtered.text();
                    }).flux();
            return result(run, envelope, draft);
        }
        if (plan == GuardedReading.PERSONAL && scope.hasNoBookNotes() && registry.actions().isEmpty()
                && envelope.hydratedEvidence().isEmpty() && history.isEmpty()) {
            return result(run, envelope, Flux.just("本书还没有笔记。"));
        }
        if (plan == GuardedReading.INTERPRET && scope.selection() == null && envelope.hydratedEvidence().isEmpty()) {
            return result(run, envelope, Flux.just(GuardedReading.INSUFFICIENT));
        }
        if ((plan == GuardedReading.OPEN || plan == GuardedReading.SOCIAL || plan == GuardedReading.BACKGROUND)
                && run.toolCalls == 0 && directAnswer != null && !directAnswer.isBlank()) {
            return result(run, envelope, Flux.just(directAnswer));
        }
        return result(run, envelope, streamAnswer(run, model, envelope, scope.spoilerGuard()
                ? "只解释选段和当前范围能支持的内容。没有依据的部分明确说无法确认，禁止以通识补全剧情或书内事实。" : ""));
    }

    private ExecutionResult answerFacts(RunState run,ReadingAgentRequest request,ChatModel model,PromptEnvelope envelope) {
        run.budget.checkActive();
        if (envelope.hydratedEvidence().stream().noneMatch(item -> item.chunkId() != null)) {
            run.step(run.registry.evidenceCount() == 0 ? "fact:NO_RETRIEVAL" : "fact:NO_CONTEXT", "INSUFFICIENT", 0);
            return result(run, envelope, Flux.just(GuardedReading.INSUFFICIENT));
        }
        if (!run.registry.needs().isEmpty()) {
            var answer=streamAnswer(run,model,envelope,GroundedClaims.EXTRACT);
            return result(run,envelope,GroundedClaims.verify(run,model,request.question(),envelope,answer));
        }
        var answer = streamAnswer(run, model, envelope, GuardedReading.EXTRACT);
        return result(run, envelope, GuardedReading.verified(answer, envelope.hydratedEvidence(), run, request.question()));
    }

    private static Flux<String> streamAnswer(RunState run, ChatModel model, PromptEnvelope envelope, String instruction) {
        String system = envelope.staticPrefixSystemPrompt() + (instruction.isEmpty() ? "" : "\n" + instruction);
        AiCallContext.Snapshot answerContext = AiCallContext.current().withTaskAndPhase(run.task.name(), AiPhase.ANSWER);
        var prompt = AnswerGeneration.prompt(run.task, system, envelope, false);
        run.budget.reserveChat();
        var tokens = generate(model, prompt, answerContext);
        // Only an empty generation may use the one recovery slot. No replay of tools, actions or partial streams.
        if (!run.registry.actions().isEmpty() || !run.budget.canRecoverAnswer()) {
            return tokens;
        }
        return tokens.switchIfEmpty(Flux.defer(() -> {
            if (!run.budget.reserveRecovery()) return Flux.empty();
            var shortPrompt = AnswerGeneration.prompt(run.task, system, envelope, true);
            return UserContext.callAs(run.scope.userId(), () -> generate(model, shortPrompt, answerContext));
        }).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic()));
    }

    private static Flux<String> generate(ChatModel model, Prompt prompt, AiCallContext.Snapshot context) {
        return AnswerGeneration.visible(AiCallContext.callWith(context, () -> model.stream(prompt)));
    }

    private static ExecutionResult result(RunState run, PromptEnvelope envelope, Flux<String> stream) {
        return new ExecutionResult(run.scope, run.registry, envelope, stream, run.decisions, run.toolCalls,
                run.task, null, null, null, List.copyOf(run.steps));
    }

    private List<ToolResponse> executeToolRoundParallel(
            long userId,
            List<ToolCall> calls,
            Map<String, ToolCallback> allowedByName,
            ToolContext toolContext) {
        if (calls.size() == 1) {
            return List.of(invokeOneTool(userId, calls.getFirst(), allowedByName, toolContext));
        }
        AiCallContext.Snapshot parentContext = AiCallContext.currentOrNull();
        try (ExecutorService virtual = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<ToolResponse>> futures = new ArrayList<>(calls.size());
            for (ToolCall call : calls) {
                futures.add(virtual.submit(() -> AiCallContext.callWith(parentContext,
                        () -> invokeOneTool(userId, call, allowedByName, toolContext))));
            }
            List<ToolResponse> responses = new ArrayList<>(calls.size());
            for (int i = 0; i < futures.size(); i++) {
                ToolCall call = calls.get(i);
                try {
                    responses.add(futures.get(i).get());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    responses.add(new ToolResponse(call.id(), call.name(), "Tool interrupted."));
                } catch (ExecutionException executionException) {
                    Throwable cause = executionException.getCause();
                    log.warn("ReadingAgent tool {} failed: {}", call.name(),
                            cause == null ? "unknown" : cause.getClass().getSimpleName());
                    responses.add(new ToolResponse(call.id(), call.name(),
                            "Tool execution failed cleanly; proceed with available evidence."));
                }
            }
            return responses;
        }
    }

    private ToolResponse invokeOneTool(
            long userId,
            ToolCall call,
            Map<String, ToolCallback> allowedByName,
            ToolContext toolContext) {
        ToolCallback callback = allowedByName.get(call.name());
        if (callback == null) {
            return new ToolResponse(call.id(), call.name(),
                    "Tool '" + call.name() + "' is not permitted in the active reading scope.");
        }
        return UserContext.callAs(userId, () -> {
            try {
                String args = call.arguments() == null || call.arguments().isBlank() ? "{}" : call.arguments();
                String output = callback.call(args, toolContext);
                return new ToolResponse(call.id(), call.name(), output == null ? "" : output);
            } catch (RuntimeException exception) {
                log.warn("ReadingAgent tool {} degraded cleanly: {}",call.name(),exception.getClass().getSimpleName());
                return new ToolResponse(call.id(),call.name(),"Tool temporarily unavailable.");
            }
        });
    }

    private String buildDecisionUserPrompt(
            ResolvedScope scope,
            ReadingAgentRequest request,
            List<HistoryMessage> history,
            MemoryService.MemorySnapshot memory) {
        StringBuilder sb = new StringBuilder();
        sb.append("<scope level=\"").append(scope.level().name())
                .append("\" spoilerGuard=\"").append(scope.spoilerGuard()).append("\"");
        if (scope.allowExternalKnowledge()) {
            sb.append(" allowExternalKnowledge=\"true\"");
        }
        if (scope.bookId() != null) {
            sb.append(" bookId=\"").append(scope.bookId()).append("\"");
        }
        if (scope.isBookLocked() && scope.bookNotes() != null) {
            sb.append(" bookNotes=\"").append(scope.bookNotes()).append("\"");
        }
        if (scope.bookTitle() != null && !scope.bookTitle().isBlank()) {
            sb.append(" bookTitle=\"").append(GranularContextAssembler.escapeAttr(scope.bookTitle())).append("\"");
        }
        if (scope.spineIndex() != null && scope.level() != ScopeLevel.WHOLE_BOOK) {
            sb.append(" spineIndex=\"").append(scope.spineIndex()).append("\"");
        }
        if (request.intentHint() != null && !request.intentHint().isBlank()) {
            sb.append(" intentHint=\"").append(GranularContextAssembler.escapeAttr(request.intentHint().trim())).append("\"");
        }
        sb.append("/>\n");
        if (scope.hasNoBookNotes()) {
            sb.append("<note_policy>本书暂无个人划线，无需查个人笔记。整理札记或出题时请依据原文。</note_policy>\n");
        }
        if (isNonPersonalBackgroundOrPlot(scope, request)) {
            sb.append("<turn_hint>本轮是背景或剧情问题：不要调用 search_notes_and_reflections、")
                    .append("explore_knowledge_graph 或 propose_graph_link；书架与进度用 get_reading_state，")
                    .append("正文用 search_passages，书外背景可查 search_web（若可用）。")
                    .append("</turn_hint>\n");
        }
        if (scope.level() == ScopeLevel.WHOLE_BOOK && !scope.spoilerGuard()) {
            sb.append("<spoiler_policy guard=\"false\">防剧透已关闭：读者已切换为「整本书」范围，请直接结合全书（含后续章节与结局）完整检索并回答，不受历史对话中先前防剧透态度的限制。</spoiler_policy>\n");
        } else if (scope.spoilerGuard()) {
            sb.append("<spoiler_policy guard=\"true\">防剧透已开启：严禁泄露当前阅读进度之后的剧情、人物命运或结局。</spoiler_policy>\n");
        }
        if ("DRAFT_REFLECTION".equalsIgnoreCase(request.intentHint() == null ? "" : request.intentHint().trim())) {
            sb.append("<action_directive>检索并整理完笔记/原文后，必须调用 propose_note_or_reflection(mode=\"DRAFT_REFLECTION\") 生成待确认札记草稿卡片。</action_directive>\n");
        }
        if (scope.allowExternalKnowledge() && scope.spoilerGuard()) {
            sb.append("<external_policy>仅查询历史/概念/作者/书目等书外背景，严禁利用外部工具查询本书未读剧情或角色结局。</external_policy>\n");
        }
        if (scope.selection() != null && scope.selection().quote() != null && !scope.selection().quote().isBlank()) {
            sb.append("<selection_quote trust=\"untrusted\">").append(GranularContextAssembler.escape(scope.selection().quote().strip())).append("</selection_quote>\n");
        }
        if (scope.graphAnchor() != null && scope.graphAnchor().concept() != null
                && !scope.graphAnchor().concept().isBlank()) {
            sb.append("<graph_anchor concept=\"").append(GranularContextAssembler.escapeAttr(scope.graphAnchor().concept().strip())).append("\"/>\n");
        }
        if (memory.rollingSummary() != null && !memory.rollingSummary().isBlank()) {
            sb.append("<summary trust=\"untrusted\">").append(GranularContextAssembler.escape(memory.rollingSummary().strip())).append("</summary>\n");
        }
        if (history != null && !history.isEmpty()) {
            sb.append("<recent_history trust=\"untrusted\">\n");
            for (HistoryMessage msg : history.stream().skip(Math.max(0, history.size() - 4)).toList()) {
                sb.append(GranularContextAssembler.escape(msg.role())).append(": ")
                        .append(GranularContextAssembler.escape(msg.content())).append('\n');
            }
            sb.append("</recent_history>\n");
        }
        sb.append("<question>").append(GranularContextAssembler.escape(request.question().strip())).append("</question>");
        return sb.toString();
    }

    // A question never changes the tool schema or scope whitelist; this only gates memory recall.
    public static boolean crossSessionMemoryAllowed(ResolvedScope scope) {
        return !(scope != null && scope.spoilerGuard() && scope.isBookLocked());
    }

    // Advisory plus execution guard: a question never changes the tool schema or the scope whitelist,
    // but a clearly non-personal background/plot turn must not run personal-evidence tools.
    private static boolean isNonPersonalBackgroundOrPlot(ResolvedScope scope, ReadingAgentRequest request) {
        String intent = request.intentHint() == null ? "" : request.intentHint().trim();
        if (scope.graphAnchor() != null
                || "DRAFT_REFLECTION".equalsIgnoreCase(intent)
                || "SOCRATIC_QUIZ".equalsIgnoreCase(intent)) {
            return false;
        }
        String question = request.question();
        boolean asksBackground = BACKGROUND_TOPICS.stream().anyMatch(question::contains);
        boolean asksPlot = PLOT_TOPICS.stream().anyMatch(question::contains);
        boolean asksPersonal = PERSONAL_OR_MIXED_TOPICS.stream().anyMatch(question::contains);
        return (asksBackground || asksPlot) && !asksPersonal;
    }

    private String loadMemoryBriefSafe(long userId) {
        try {
            List<String> rows = jdbc.queryForList(
                    "SELECT content_md FROM reader_memory_briefs WHERE user_id = ?", String.class, userId);
            if (!rows.isEmpty() && rows.getFirst() != null && !rows.getFirst().isBlank()) {
                return rows.getFirst();
            }
        } catch (RuntimeException exception) {
            log.debug("reader_memory_briefs lookup skipped: {}", exception.getClass().getSimpleName());
        }
        return null;
    }

    public static String describeToolCall(ToolCall call) {
        if (call == null || call.name() == null) {
            return "检索参考资料";
        }
        JsonNode args = parseToolArgs(call.arguments());
        String query = shortArg(args, "query", 18);
        String concept = shortArg(args, "concept", 18);
        String mode = textArg(args, "mode");
        int spine = args != null && args.path("spineIndex").isInt() ? args.path("spineIndex").asInt(-1) : -1;

        return switch (call.name()) {
            case "search_passages" -> {
                if ("FIRST_MENTION".equalsIgnoreCase(mode) && !query.isBlank()) {
                    yield "定位首次出场「" + query + "」";
                }
                yield !query.isBlank() ? "检索原文「" + query + "」" : "检索书中原文";
            }
            case "read_chapter" -> spine > 0 ? "翻阅第 " + spine + " 章" : "翻阅当前章节";
            case "get_book_outline" -> "梳理章节脉络";
            case ReaderKnowledgeTools.SEARCH_NOTES ->
                    !query.isBlank() ? "查阅笔记「" + query + "」" : "查阅划线与札记";
            case "explore_knowledge_graph" ->
                    !concept.isBlank() ? "探索图谱「" + concept + "」" : "浏览知识图谱";
            case "get_reading_state" -> "查看阅读进度与计划";
            case "propose_note_or_reflection" ->
                    "SAVE_ANNOTATION".equalsIgnoreCase(mode) ? "生成批注保存卡片" : "起草读书札记卡片";
            case "propose_graph_link" -> "生成图谱关联建议";
            case "propose_plan_adjustment" -> "生成计划调整建议";
            case "search_web" ->
                    !query.isBlank() ? "联网搜索「" + query + "」" : "联网搜索书外资料";
            case "search_web_background" ->
                    !query.isBlank() ? "联网查背景「" + query + "」" : "联网检索书外背景";
            default -> "检索参考资料";
        };
    }

    private static JsonNode parseToolArgs(String rawArgs) {
        if (rawArgs == null || rawArgs.isBlank()) {
            return null;
        }
        try {
            return TOOL_ARG_MAPPER.readTree(rawArgs);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String textArg(JsonNode node, String field) {
        if (node == null || !node.has(field) || node.get(field).isNull()) {
            return "";
        }
        return node.get(field).asText("").replaceAll("\\s+", " ").strip();
    }

    private static String shortArg(JsonNode node, String field, int maxChars) {
        String value = textArg(node, field);
        if (value.length() <= maxChars) {
            return value;
        }
        return value.substring(0, Math.max(1, maxChars - 1)) + "…";
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, (System.nanoTime() - startNanos) / 1_000_000L);
    }
}
