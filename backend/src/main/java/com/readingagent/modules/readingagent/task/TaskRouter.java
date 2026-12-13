package com.readingagent.modules.readingagent.task;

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
    public enum Task { LEGACY, EXPLAIN_SELECTION, ENTITY_RECALL, CROSS_BOOK_COMPARE, DIRECT_STATS }

    private static final Pattern NAME = Pattern.compile("[\\p{IsHan}\\p{IsLatin}]+(?:[ ·・'-][\\p{IsHan}\\p{IsLatin}]+)*");
    private static final Pattern EXPLANATION = Pattern.compile(
            "(?:请?(?:解释(?:一下)?|如何理解)这(?:句话?|段话?|个比喻)|这里的(?:线索|比喻|指代)指什么"
                    + "|这(?:句话?|段话?)(?:是什么意思|表达了什么(?:态度|含义|意思)?))[。？?]?");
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

    public Task route(ResolvedScope scope, ReadingAgentRequest request) {
        if (directStats && scope.level() == ScopeLevel.LIBRARY && scope.bookId() == null
                && scope.graphAnchor() == null && scope.selection() == null
                && !scope.allowExternalKnowledge()
                && (request.intentHint() == null || request.intentHint().isBlank())
                && DirectStatsRequest.parse(request.question()).isPresent()) {
            return Task.DIRECT_STATS;
        }
        if (compare && scope.graphAnchor() == null && scope.selection() == null
                && (request.intentHint() == null || "IDEA_SYNTHESIS".equals(request.intentHint()))
                && ComparisonRequest.parse(request.question()).isPresent()) {
            return Task.CROSS_BOOK_COMPARE;
        }
        if (scope.level() != ScopeLevel.SELECTION || !scope.isBookLocked() || !scope.spoilerGuard()
                || scope.selection() == null || scope.selection().quote() == null
                || scope.selection().quote().isBlank() || scope.graphAnchor() != null
                || scope.allowExternalKnowledge()) {
            return Task.LEGACY;
        }
        String question = request.question().strip();
        String quote = scope.selection().quote().strip().replaceAll("\\s+", " ");
        if (explain && "EXPLAIN_SELECTION".equals(request.intentHint())) {
            String label = quote.length() > 24 ? quote.substring(0, 24) + "…" : quote;
            if (EXPLANATION.matcher(question).matches()
                    || question.equals("请结合前后文，解释「" + label + "」这段话的含义及其在当前章节中的作用。")) {
                return Task.EXPLAIN_SELECTION;
            }
        }
        if (recall && "WHO_IS_THIS".equals(request.intentHint()) && isNameCandidate(quote)
                && (question.equals("「" + quote + "」是谁（或指什么）？请结合上下文解释。")
                    || question.matches("「?" + Pattern.quote(quote) + "」?(?:是谁|指谁|有何身份)[？?]?"))) {
            return Task.ENTITY_RECALL;
        }
        return Task.LEGACY;
    }

    public static boolean isNameCandidate(String term) {
        return term != null && term.length() <= 24 && NAME.matcher(term).matches();
    }
}
