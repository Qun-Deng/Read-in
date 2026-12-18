package com.readingagent.modules.readingagent.context;

import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.readingagent.model.AgentActionProposal;
import com.readingagent.modules.retrieval.digest.ChapterDigestVO;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thread-safe, per-turn evidence store for two-stage evidence hydration:
 * <ol>
 *   <li>Tools register full evidence items here and return compact (&le; 60 char) index cards to the LLM
 *       during the reasoning loop, avoiding multi-turn context bloat.</li>
 *   <li>Before the final answer stream, {@link GranularContextAssembler} hydrates Top-K full items
 *       using the stable {@code [C#]}, {@code [N#]}, {@code [R#]} labels assigned here.</li>
 * </ol>
 */
public class EvidenceRegistry {
    public static final int MAX_INDEX_CARD_CHARS = 220;
    static final int INDEX_CARD_EXCERPT_CHARS = 180;

    public record RegisteredEvidence(
            EvidenceItem item,
            Integer chunkIndex,
            String sectionRole,
            int registrationOrder) {
    }

    private final Map<String, RegisteredEvidence> byKey = new LinkedHashMap<>();
    private final Map<Integer, ChapterDigestVO> digestsBySpine = new LinkedHashMap<>();
    private final Set<String> facts = new LinkedHashSet<>();
    public record Need(String aspect, List<String> labels) {}
    private final List<Need> needs = new ArrayList<>();

    public synchronized void registerNeed(String aspect, List<RegisteredEvidence> hits) {
        needs.add(new Need(aspect, List.of()));
        prioritize(needs.size() - 1, hits);
    }

    /** Reuse stable citation labels on a correction, but prefer the newly found evidence. */
    public synchronized void prioritize(int need, List<RegisteredEvidence> hits) {
        var labels = new LinkedHashSet<String>();
        for (var hit : hits) {
            var item=hit.item();
            if (item.type()!=EvidenceType.PASSAGE) continue;
            var bound=registerPassage(item.chunkId(),item.bookId(),item.bookTitle(),item.chapterTitle(),
                    item.text(),item.spineIndex(),hit.chunkIndex(),hit.sectionRole());
            if (bound!=null) labels.add(bound.item().label());
        }
        var prior = needs.get(need);
        labels.addAll(prior.labels());
        needs.set(need, new Need(prior.aspect(), List.copyOf(labels)));
    }

    public synchronized List<Need> needs() { return List.copyOf(needs); }
    private final List<AgentActionProposal> actions = new ArrayList<>();
    private int chunkCounter = 0;
    private int noteCounter = 0;
    private int reflectionCounter = 0;
    private int sequence = 0;

    public synchronized RegisteredEvidence registerPassage(
            Long chunkId,
            Long bookId,
            String bookTitle,
            String chapterTitle,
            String text,
            Integer spineIndex,
            Integer chunkIndex,
            String sectionRole) {
        if (chunkId == null || text == null || text.isBlank()) {
            return null;
        }
        String key = "PASSAGE:" + bookId + ":" + chunkId;
        RegisteredEvidence existing = byKey.get(key);
        if (existing != null) {
            return existing;
        }
        String label = "C" + (++chunkCounter);
        EvidenceItem item = new EvidenceItem(
                label, EvidenceType.PASSAGE, null, null, chunkId,
                bookId, bookTitle, chapterTitle, text, null, spineIndex);
        RegisteredEvidence registered = new RegisteredEvidence(item, chunkIndex, sectionRole, ++sequence);
        byKey.put(key, registered);
        return registered;
    }

    public synchronized RegisteredEvidence registerItem(EvidenceItem raw) {
        if (raw == null || raw.text() == null || raw.text().isBlank()) {
            return null;
        }
        Long refId = switch (raw.type()) {
            case NOTE -> raw.noteId();
            case REFLECTION -> raw.reflectionId();
            case PASSAGE -> raw.chunkId();
        };
        if (refId == null) {
            return null;
        }
        String key = raw.type().name() + ":" + raw.bookId() + ":" + refId;
        RegisteredEvidence existing = byKey.get(key);
        if (existing != null) {
            return existing;
        }
        String label = switch (raw.type()) {
            case NOTE -> "N" + (++noteCounter);
            case REFLECTION -> "R" + (++reflectionCounter);
            case PASSAGE -> "C" + (++chunkCounter);
        };
        EvidenceItem labeled = raw.withLabel(label);
        RegisteredEvidence registered = new RegisteredEvidence(labeled, null, null, ++sequence);
        byKey.put(key, registered);
        return registered;
    }

    public synchronized void addDigest(ChapterDigestVO digest) {
        if (digest != null) {
            digestsBySpine.put(digest.spineIndex(), digest);
        }
    }

    public synchronized void addFact(String fact) {
        if (fact != null && !fact.isBlank()) {
            facts.add(fact.strip());
        }
    }

    public synchronized void addFacts(List<String> newFacts) {
        if (newFacts != null) {
            newFacts.forEach(this::addFact);
        }
    }

    public synchronized void addAction(AgentActionProposal proposal) {
        if (proposal != null) {
            actions.add(proposal);
        }
    }

    public synchronized List<RegisteredEvidence> allRegistered() {
        return List.copyOf(byKey.values());
    }

    public synchronized List<EvidenceItem> allEvidence() {
        return byKey.values().stream().map(RegisteredEvidence::item).toList();
    }

    public synchronized List<ChapterDigestVO> chapterDigests() {
        return digestsBySpine.values().stream()
                .sorted(java.util.Comparator.comparingInt(ChapterDigestVO::spineIndex))
                .toList();
    }

    public synchronized List<String> facts() {
        return List.copyOf(facts);
    }

    public synchronized List<AgentActionProposal> actions() {
        return List.copyOf(actions);
    }

    public synchronized int evidenceCount() {
        return byKey.size();
    }

    /**
     * Compact (&le; 220 char) index card returned to the LLM inside ToolResponseMessage during
     * reasoning turns so the model can judge sufficiency in one round while full passages are
     * hydrated once for the final answer.
     */
    public static String toCompactIndexCard(RegisteredEvidence entry) {
        if (entry == null) {
            return "";
        }
        EvidenceItem item = entry.item();
        String book = item.bookTitle() == null || item.bookTitle().isBlank() ? "" : "《" + truncate(item.bookTitle(), 14) + "》";
        String chapter = item.chapterTitle() == null || item.chapterTitle().isBlank() ? "" : "·" + truncate(item.chapterTitle(), 16);
        String flat = item.text() == null ? "" : item.text().replaceAll("\\s+", " ").strip();
        String snippet = truncate(flat, INDEX_CARD_EXCERPT_CHARS);
        String intent = item.color() == null ? "" : item.color().intent() + " ";
        String card = "[" + item.label() + "] " + intent + book + chapter + " \"" + snippet + "\"";
        return card.length() <= MAX_INDEX_CARD_CHARS ? card : card.substring(0, MAX_INDEX_CARD_CHARS - 1) + "…";
    }

    private static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text == null ? "" : text;
        }
        return text.substring(0, Math.max(1, maxChars - 1)) + "…";
    }
}
