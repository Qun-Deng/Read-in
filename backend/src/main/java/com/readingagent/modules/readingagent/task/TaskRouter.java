package com.readingagent.modules.readingagent.task;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** High-confidence shortcuts only. A hint never changes the server-resolved scope. */
@Component
public class TaskRouter {
    public enum Task { LEGACY, EXPLAIN_SELECTION, ENTITY_RECALL, CROSS_BOOK_COMPARE, DIRECT_STATS, HISTORY_UNAVAILABLE, RESUME_READING, LINKED_READING, MEMORY_RECALL }

    public record Decision(Task task, String subject) {
        Decision(Task task) { this(task, null); }
    }

    private static final Pattern NAME = Pattern.compile("[\\p{IsHan}\\p{IsLatin}]+(?:[ ·・'-][\\p{IsHan}\\p{IsLatin}]+)*");
    private static final Pattern EXPLANATION = Pattern.compile(
            "(?:请?(?:解释(?:一下)?|如何理解)这(?:句话?|段话?|个比喻)|这里的(?:线索|比喻|指代)指什么"
                    + "|这(?:句话?|段话?)(?:是什么意思|表达了什么(?:态度|含义|意思)?))[。？?]?");
    private static final Pattern IDENTITY = Pattern.compile(
            "(?:请问|请告诉我|我想知道)?\\s*(?:「([^」]+)」|“([^”]+)”|([^「」“”]+?))\\s*"
                    + "(?:是谁|指谁|是何人|是什么人|有何身份|是什么身份|的身份是什么)(?:啊|呀|呢|来着)?[。？?]?");
    private static final Pattern POINTING = Pattern.compile(
            "(?:请问)?(?:这|这个人|这个名字|这位|这里)(?:是谁|指谁|指的是谁|是什么人)[。？?]?");
    private static final Pattern HISTORY = Pattern.compile(
            "(?:我们)?(?:刚才|刚刚|上次|之前)(?:我们)?(?:聊到哪(?:里|儿)?了|说到哪(?:里|儿)?了|聊了什么|说了什么)[。？?]?");
    private static final Pattern FREE_NAME = Pattern.compile("[\\p{IsHan}]{2,5}|[\\p{IsLatin}]+(?:[ '-][\\p{IsLatin}]+){0,2}");
    private static final Pattern LOCAL_READING = Pattern.compile(
            "为什么|为何|何以|解释|意思|理解|比喻|含义|论证|怎么|怎样|如何|作者想|本段|这段|此处|这里|自己的话|简述|概括");
    private static final Pattern NEEDS_LOOKUP = Pattern.compile(
            "笔记|批注|划线|札记|联网|背景|上次|刚才|跨书|另一本|查找|首次|谁|哪一章|结局|后文|后续|后来|未来|接下来|下一|剧透|暗示|预言|命运|姓什么|叫什么");
    private static final Pattern SOURCE_READING = Pattern.compile(
            "注释|脚注|注文|注解|译注|注在哪|译作|译成|原书怎么|原文怎么|书上怎么|这个版本|本版|这版");

    public static boolean asksForEditionText(String question) {
        return SOURCE_READING.matcher(question).find();
    }
    private static final Pattern MIXED = Pattern.compile("和|与|及|还有|笔记|批注|作者|书中|里面|主角|第.章|的|这个|那个|谁|关系|解释|根据|结合|查查|分析|前面|刚才|之前|上次");
    private final boolean explain;
    private final boolean recall;
    private final boolean compare;
    private final boolean directStats;

    public TaskRouter(boolean explain, boolean recall, boolean compare) {
        this(explain, recall, compare, false);
    }

    @Autowired
    public TaskRouter(@Value("${readingagent.routes.explain-selection:false}") boolean explain,
                      @Value("${readingagent.routes.entity-recall:false}") boolean recall,
                      @Value("${readingagent.routes.cross-book-compare:false}") boolean compare,
                      @Value("${readingagent.routes.direct-stats:false}") boolean directStats) {
        this.explain = explain;
        this.recall = recall;
        this.compare = compare;
        this.directStats = directStats;
    }

    public Decision route(ResolvedScope scope, ReadingAgentRequest request, boolean hasHistory) {
        if (request.readingLink() != null) {
            request.readingLink().validate(request, scope);
            return new Decision(Task.LINKED_READING);
        }
        String question = request.question().strip();
        String hint = request.intentHint() == null ? "" : request.intentHint().strip();
        boolean plain = hint.isEmpty() || "SELECTION_QA".equals(hint);
        if ("RESUME_READING".equals(hint)) {
            if (scope.level() != ScopeLevel.READ_SO_FAR || !scope.isBookLocked() || !scope.spoilerGuard()
                    || scope.selection() != null || scope.graphAnchor() != null || scope.allowExternalKnowledge()) {
                throw new BusinessException(400, "续读回顾仅支持本书已读范围");
            }
            return new Decision(Task.RESUME_READING);
        }
        if (scope.level() == ScopeLevel.LIBRARY && scope.bookId() == null && !scope.spoilerGuard()
                && scope.graphAnchor() == null && scope.selection() == null && !scope.allowExternalKnowledge()
                && hint.isEmpty() && !hasHistory
                && com.readingagent.modules.memory.repository.PreferenceRecall.explicitQuestion(question)) {
            return new Decision(Task.MEMORY_RECALL);
        }
        if (directStats && scope.level() == ScopeLevel.LIBRARY && scope.bookId() == null
                && scope.graphAnchor() == null && scope.selection() == null
                && !scope.allowExternalKnowledge()
                && hint.isEmpty()
                && DirectStatsRequest.parse(request.question()).isPresent()) {
            return new Decision(Task.DIRECT_STATS);
        }
        if (compare && scope.graphAnchor() == null && scope.selection() == null
                && (hint.isEmpty() || "IDEA_SYNTHESIS".equals(hint))
                && ComparisonRequest.parse(request.question()).isPresent()) {
            return new Decision(Task.CROSS_BOOK_COMPARE);
        }
        if (!scope.isBookLocked() || !scope.spoilerGuard() || scope.graphAnchor() != null
                || scope.allowExternalKnowledge()) return new Decision(Task.LEGACY);
        if (!hasHistory && hint.isEmpty() && scope.selection() == null && HISTORY.matcher(question).matches()) {
            return new Decision(Task.HISTORY_UNAVAILABLE);
        }

        String quote = scope.selection() == null ? null : scope.selection().quote();
        boolean selected = scope.level() == ScopeLevel.SELECTION && quote != null && !quote.isBlank();
        if (selected) {
            quote = quote.strip().replaceAll("\\s+", " ");
            String label = quote.length() > 24 ? quote.substring(0, 24) + "…" : quote;
            if (explain && !asksForEditionText(question) && (plain || "EXPLAIN_SELECTION".equals(hint))
                    && (EXPLANATION.matcher(question).matches()
                    || ("EXPLAIN_SELECTION".equals(hint) && LOCAL_READING.matcher(question).find()
                            && !NEEDS_LOOKUP.matcher(question).find())
                    || question.equals("请解释「" + label + "」这段话的含义。")
                    || question.equals("请结合前后文，解释「" + label + "」这段话的含义及其在当前章节中的作用。"))) {
                return new Decision(Task.EXPLAIN_SELECTION);
            }
        }
        if (!recall || !(plain || "WHO_IS_THIS".equals(hint))) return new Decision(Task.LEGACY);
        if (selected && quote.matches(".{2,}[和与及].{2,}")) return new Decision(Task.LEGACY);
        if (selected && isNameCandidate(quote) && (POINTING.matcher(question).matches()
                || question.equals("「" + quote + "」是谁（或指什么）？请结合上下文解释。"))) {
            return new Decision(Task.ENTITY_RECALL, quote);
        }
        var match = IDENTITY.matcher(question);
        if (!match.matches()) return new Decision(Task.LEGACY);
        String name = match.group(1) != null ? match.group(1) : match.group(2) != null ? match.group(2) : match.group(3);
        name = name.strip().replaceAll("\\s+", " ");
        if (name.matches("(?:他|她|它|这个人|此人)(?:到底|究竟)?") && !selected) return new Decision(Task.LEGACY);
        if (selected && name.equals(quote) && isNameCandidate(name)) {
            return new Decision(Task.ENTITY_RECALL, name);
        }
        // Without a selection, only a short, explicit name in the guarded book drawer is unambiguous.
        if (scope.level() == ScopeLevel.READ_SO_FAR && scope.selection() == null && hint.isEmpty()
                && isNameCandidate(name) && FREE_NAME.matcher(name).matches() && !MIXED.matcher(name).find()) {
            return new Decision(Task.ENTITY_RECALL, name);
        }
        return new Decision(Task.LEGACY);
    }

    public static boolean isNameCandidate(String term) {
        return term != null && term.length() <= 24 && NAME.matcher(term).matches();
    }
}
