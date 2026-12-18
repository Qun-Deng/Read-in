package com.readingagent.modules.readingagent.engine;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.readingagent.engine.ComparisonJudge.Need;
import com.readingagent.modules.readingagent.model.ComparisonClarification;
import com.readingagent.modules.readingagent.model.ComparisonClarification.Edition;
import com.readingagent.modules.readingagent.task.ComparisonRequest;
import com.readingagent.modules.readingagent.tool.ReaderKnowledgeTools;
import com.readingagent.modules.readingagent.tool.ScopeAwareToolBinder;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Read-only, two-book workflow. The model never supplies book IDs, tools or access scope. */
@Component
final class CrossBookComparison {
    record Book(long id, String title, String author, String filename, String hash) {
        Book(long id, String title, String author) {
            this(id, title, author, null, null);
        }

        Edition edition() {
            return new Edition(id, author, filename, hash);
        }
    }
    record Search(Need need, Book book, String query) {}
    record Result(List<EvidenceItem> items, long elapsedMs) {}
    record Plan(List<Book> books, ComparisonRequest request, Set<Need> unavailable, String clarification,
                ComparisonClarification pending) {
        Plan(List<Book> books, ComparisonRequest request, Set<Need> unavailable, String clarification) {
            this(books, request, unavailable, clarification, null);
        }
    }
    record Answer(String outcome, String message, boolean synthesize) {}

    private final JdbcTemplate jdbc;
    private final RagRetrievalService rag;
    private final ReaderKnowledgeTools knowledge;
    private final ScopeAwareToolBinder binder;
    private final ComparisonJudge judge;

    CrossBookComparison(JdbcTemplate jdbc, RagRetrievalService rag, ReaderKnowledgeTools knowledge,
                        ScopeAwareToolBinder binder, ComparisonJudge judge) {
        this.jdbc = jdbc;
        this.rag = rag;
        this.knowledge = knowledge;
        this.binder = binder;
        this.judge = judge;
    }

    Plan gather(RunState run, String question, ChatModel model) {
        return gather(run, question, model, 0, null);
    }

    Plan gather(RunState run, String question, ChatModel model, long questionId, ComparisonClarification.Reply reply) {
        var request = ComparisonRequest.parse(question).orElseThrow();
        var books = new ArrayList<Book>();
        var unavailable = EnumSet.noneOf(Need.class);
        if (run.scope.isBookLocked() || run.scope.bookId() != null || run.scope.spoilerGuard()) {
            return new Plan(books, request, unavailable, "当前范围只允许查阅本书。请切换到全书架后再比较两本书。");
        }
        var allowed = binder.bindMap(run.scope.level());
        if (!allowed.containsKey("search_passages")
                || (request.notes() && !allowed.containsKey(ReaderKnowledgeTools.SEARCH_NOTES))) {
            throw new BusinessException(403, "Comparison lookup not allowed");
        }
        if (reply != null && reply.cancelled()) {
            return new Plan(books, request, unavailable, "已取消这次比较。");
        }
        var matchesByTitle = new ArrayList<List<Book>>();
        for (var title : request.titles()) {
            run.budget.checkActive();
            var matches = jdbc.query("""
                    SELECT id, title, author, original_filename, file_hash FROM books
                    WHERE user_id = ? AND title = ? AND (CAST(? AS text) IS NULL OR author = ?)
                    ORDER BY id LIMIT 6
                    """, (rs, i) -> new Book(rs.getLong("id"), rs.getString("title"), rs.getString("author"),
                            rs.getString("original_filename"), rs.getString("file_hash")),
                    run.scope.userId(), title.name(), title.author(), title.author());
            matchesByTitle.add(matches);
        }
        var editions = matchesByTitle.stream().map(group -> group.stream().map(Book::edition).toList()).toList();
        if (reply != null && !editions.equals(reply.pending().editions())) {
            return new Plan(books, request, unavailable, "书架中的版本已变化，请重新提出比较问题。");
        }
        int firstChoice = 0;
        for (int slot = 0; slot < 2; slot++) {
            var title = request.titles().get(slot);
            var matches = matchesByTitle.get(slot);
            if (matches.isEmpty()) {
                return new Plan(books, request, unavailable, "书架中未匹配到指定的《" + title.name()
                        + "》。请核对版本，使用书架上的完整书名重新提问。");
            }
            if (matches.size() > 5) {
                return new Plan(books, request, unavailable, "《" + title.name() + "》版本较多，请补充作者或区分书名后重新提问。");
            }
            int choice = 0;
            if (matches.size() > 1) {
                if (reply != null && reply.pending().slot() > slot) {
                    choice = reply.pending().firstChoice();
                } else if (reply != null && reply.pending().slot() == slot && reply.choice() >= 0) {
                    choice = reply.choice();
                } else {
                    var pending = new ComparisonClarification(reply == null ? questionId : reply.pending().questionId(),
                            run.scope.allowExternalKnowledge(), editions, slot, firstChoice);
                    return new Plan(books, request, unavailable, "《" + title.name() + "》有多个版本，请选择要比较的"
                            + (slot == 0 ? "第一本" : "第二本") + "书：\n\n" + String.join("\n", pending.choices()), pending);
                }
            }
            if (slot == 0) firstChoice = choice;
            Book found = matches.get(choice);
            if (matches.size() > 1) {
                String author = found.author == null || found.author.isBlank() ? "" : "，作者：" + found.author;
                books.add(new Book(found.id, found.title + "（版本 " + (choice + 1) + author + "）", found.author));
            } else {
                books.add(title.author() == null ? found : new Book(found.id,
                        found.title + "（作者：" + found.author + "）", found.author));
            }
        }
        if (books.getFirst().id == books.getLast().id) {
            return new Plan(books, request, unavailable, "两处书名指向同一本书，请指定两本不同的书。");
        }
        var titles = books.stream().map(Book::title).toList();
        var topics = request.searchTopics(question);
        // Both titles and comparison topics are already resolved. Keep the optional call for missing-side recovery.
        var searches = new ArrayList<Search>();
        for (Need need : Need.values()) {
            if (need.personal && !request.notes()) continue;
            searches.add(new Search(need, books.get(need.book), need.personal ? "" : topics.get(need.book)));
        }
        var verified = new EnumMap<Need, EvidenceItem>(Need.class);
        var first = search(run, searches, unavailable, false);
        for (Search query : searches) {
            var side = query.need();
            run.step("compare:SEARCH_" + side, "候选 " + first.getOrDefault(side, List.of()).size(), 0);
        }
        if (!first.isEmpty()) {
            var assessment = judge.assess(run, model, question, first, titles, topics);
            if (assessment.failed()) unavailable.addAll(first.keySet());
            verified.putAll(assessment.verified());
            if (run.budget.canDecide() && !assessment.retries().isEmpty()) {
                var retries = new ArrayList<Search>();
                for (var entry : assessment.retries().entrySet()) {
                    Need need = entry.getKey();
                    if (need.personal && !request.notesForEach()
                            && (verified.containsKey(Need.A_NOTE) || verified.containsKey(Need.B_NOTE))) continue;
                    if (!need.personal && entry.getValue().equalsIgnoreCase(topics.get(need.book))) continue;
                    retries.add(new Search(need, books.get(need.book), entry.getValue()));
                }
                if (!retries.isEmpty()) {
                    var more = search(run, retries, unavailable, true);
                    // Never pay to assess the same windows twice, nor re-open already satisfied needs.
                    more.replaceAll((need, items) -> items.stream().filter(item -> !first.get(need).contains(item)).toList());
                    more.values().removeIf(List::isEmpty);
                    if (!more.isEmpty()) {
                        var second = judge.assess(run, model, question, more, titles, topics);
                        if (second.failed()) unavailable.addAll(more.keySet());
                        verified.putAll(second.verified());
                    }
                }
            }
        }
        run.budget.checkActive();
        // Enum order, not worker completion order, determines citation labels.
        verified.values().forEach(run.registry::registerItem);
        return new Plan(List.copyOf(books), request, unavailable, null);
    }

    private Map<Need, List<EvidenceItem>> search(RunState run, List<Search> queries, Set<Need> unavailable,
                                                 boolean retry) {
        var results = new EnumMap<Need, List<EvidenceItem>>(Need.class);
        int reserved = run.budget.reserveTools(queries.size());
        queries.subList(reserved, queries.size()).forEach(query -> unavailable.add(query.need));
        AiCallContext.Snapshot parentContext = AiCallContext.currentOrNull();
        var workers = Executors.newVirtualThreadPerTaskExecutor();
        var futures = new ArrayList<Future<Result>>();
        try {
            for (var query : queries.subList(0, reserved)) {
                run.budget.checkActive();
                run.toolCalls++;
                futures.add(workers.submit(() -> UserContext.callAs(run.scope.userId(),
                        () -> AiCallContext.callWith(parentContext,
                                () -> lookup(run.scope.userId(), query, retry)))));
            }
            for (int i = 0; i < futures.size(); i++) {
                Search query = queries.get(i);
                String action = (retry ? "补查" : "检索") + "《" + query.book.title + "》"
                        + (query.need.personal ? "的个人记录" : "的原文");
                String node = query.need.personal ? "tool:" + ReaderKnowledgeTools.SEARCH_NOTES : "tool:search_passages";
                try {
                    Result result = futures.get(i).get(run.budget.remainingNanos(), TimeUnit.NANOSECONDS);
                    results.put(query.need, result.items);
                    run.step(node, action + "，候选 " + result.items.size() + " 条", result.elapsedMs);
                } catch (ExecutionException ex) {
                    if (ex.getCause() instanceof CancellationException cancelled) throw cancelled;
                    unavailable.add(query.need);
                    run.step(node, action + "，暂不可用", 0);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new CancellationException("Comparison interrupted");
        } catch (TimeoutException ex) {
            throw new BusinessException(504, "Comparison deadline exceeded");
        } finally {
            workers.shutdownNow();
        }
        return results;
    }

    private Result lookup(long userId, Search search, boolean retry) {
        long start = System.nanoTime();
        var book = search.book;
        var items = new ArrayList<EvidenceItem>();
        if (search.need.personal) {
            for (var item : knowledge.comparisonNotes(userId, book.id, search.query)) {
                if (Long.valueOf(book.id).equals(item.bookId()) && item.type() != EvidenceType.PASSAGE) {
                    items.add(window(item, search.query, book.title));
                }
            }
        } else {
            var candidates = rag.retrieve(book.id, search.query, retry ? 6 : 4, null);
            for (var chunk : com.readingagent.modules.rag.rerank.PassageRanker.order(search.query, candidates)) {
                if (!Long.valueOf(book.id).equals(chunk.bookId()) || !"BODY".equals(chunk.sectionRole())) continue;
                var anchor = chunk.anchor();
                items.add(window(new EvidenceItem(null, EvidenceType.PASSAGE, null, null, chunk.chunkId(),
                        book.id, book.title, anchor == null ? null : anchor.chapterTitle(), chunk.content(),
                        null, anchor == null ? null : anchor.spineIndex()), search.query, book.title));
                if (items.size() == 6) break;
            }
        }
        return new Result(items, (System.nanoTime() - start) / 1_000_000);
    }

    private static EvidenceItem window(EvidenceItem item, String query, String title) {
        String text = item.text();
        if (text.length() > 600) {
            int at = text.indexOf(query);
            if (at < 0 && !query.isBlank()) {
                var relevance = new com.readingagent.modules.readingagent.context.PassageRelevance(query);
                int best = 0;
                for (int i = 0; i < text.length(); i += 100) {
                    int score = relevance.score(text.substring(i, Math.min(i+200, text.length())));
                    if (score > best) {
                        at = i;
                        best = score;
                    }
                }
            }
            int start = Math.max(0, Math.min(at - 200, text.length() - 600));
            if (start > 0 && Character.isLowSurrogate(text.charAt(start))) start--;
            int end = start + 600;
            if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
            text = text.substring(start, end);
        }
        return new EvidenceItem(null, item.type(), item.noteId(), item.reflectionId(), item.chunkId(), item.bookId(),
                title, item.chapterTitle(), text, item.cfi(), item.spineIndex(), item.color());
    }

    /** Re-evaluate the actual prompt after hydration, never just the number of hits. */
    Answer answer(Plan plan, List<EvidenceItem> visible) {
        if (plan.clarification != null) return new Answer("CLARIFY", plan.clarification, false);
        var present = EnumSet.noneOf(Need.class);
        var missing = new ArrayList<String>();
        for (Need need : Need.values()) {
            if (need.personal && !plan.request.notes()) continue;
            Book book = plan.books.get(need.book);
            boolean found = visible.stream().anyMatch(item -> Long.valueOf(book.id).equals(item.bookId())
                    && need.personal == (item.type() != EvidenceType.PASSAGE));
            if (found) present.add(need);
            else if (!need.personal || plan.request.notesForEach()) {
                missing.add("《" + book.title + "》" + (need.personal ? "的个人记录" : "的原文")
                        + (plan.unavailable.contains(need) ? "暂时无法核验" : "未找到可核验的相关片段"));
            }
        }
        if (plan.request.notes() && !plan.request.notesForEach()
                && !present.contains(Need.A_NOTE) && !present.contains(Need.B_NOTE)) {
            missing.add(plan.unavailable.stream().anyMatch(n -> n.personal)
                    ? "个人记录暂时无法核验" : "未找到相关个人记录");
        }
        String notice = missing.isEmpty() ? "" : String.join("；", missing) + "。\n\n";
        if (present.contains(Need.A_TEXT) && present.contains(Need.B_TEXT)) {
            return new Answer(missing.isEmpty() ? "COMPLETE" : "PARTIAL", notice, true);
        }
        var text = new StringBuilder(notice).append("目前不能据此比较两本书。");
        for (var item : visible) {
            text.append("\n\n《").append(item.bookTitle()).append("》")
                    .append(item.type() == EvidenceType.PASSAGE ? "原文" : "个人记录")
                    .append("：“").append(item.text()).append("” [").append(item.label()).append("]");
        }
        return new Answer(visible.isEmpty() ? "ABSTAIN" : "PARTIAL", text.toString(), false);
    }
}
