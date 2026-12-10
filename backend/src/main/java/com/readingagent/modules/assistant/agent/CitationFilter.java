package com.readingagent.modules.assistant.agent;

import com.readingagent.modules.assistant.model.EvidenceItem;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps citation markers that point at real evidence, drops invented ones, lists what was cited,
 * and buffers partial trailing markers so forged citations never flash during token streaming.
 */
public final class CitationFilter {
    private static final Pattern MARKER = Pattern.compile("\\[([CNR][1-9][0-9]{0,3})]");
    private static final Pattern PARTIAL = Pattern.compile("\\[(?:[CNR][0-9]{0,4})?\\z");

    public record Result(String text, List<EvidenceItem> cited) {
    }

    private CitationFilter() {
    }

    public static String drainCompleteText(List<EvidenceItem> evidence, StringBuilder pending) {
        Matcher suffix = PARTIAL.matcher(pending);
        int end = suffix.find() ? suffix.start() : pending.length();
        String ready = pending.substring(0, end);
        pending.delete(0, end);
        return sanitizePreservingWhitespace(ready, evidence);
    }

    public static String flushPending(List<EvidenceItem> evidence, StringBuilder pending) {
        if (pending.isEmpty()) {
            return "";
        }
        String rest = pending.toString();
        pending.setLength(0);
        return sanitizePreservingWhitespace(rest, evidence);
    }

    public static Result apply(String answer, List<EvidenceItem> evidence) {
        Map<String, EvidenceItem> byLabel = indexByLabel(evidence);
        Map<String, EvidenceItem> cited = new LinkedHashMap<>();
        Matcher matcher = MARKER.matcher(answer == null ? "" : answer);
        StringBuilder text = new StringBuilder();
        while (matcher.find()) {
            EvidenceItem item = byLabel.get(matcher.group(1));
            if (item != null) {
                cited.putIfAbsent(item.label(), item);
            }
            matcher.appendReplacement(text, item == null ? "" : Matcher.quoteReplacement(matcher.group()));
        }
        matcher.appendTail(text);
        return new Result(text.toString().strip(), List.copyOf(cited.values()));
    }

    private static String sanitizePreservingWhitespace(String chunk, List<EvidenceItem> evidence) {
        if (chunk.isEmpty() || chunk.indexOf('[') < 0) {
            return chunk;
        }
        Map<String, EvidenceItem> byLabel = indexByLabel(evidence);
        Matcher matcher = MARKER.matcher(chunk);
        StringBuilder text = new StringBuilder();
        while (matcher.find()) {
            EvidenceItem item = byLabel.get(matcher.group(1));
            matcher.appendReplacement(text, item == null ? "" : Matcher.quoteReplacement(matcher.group()));
        }
        matcher.appendTail(text);
        return text.toString();
    }

    private static Map<String, EvidenceItem> indexByLabel(List<EvidenceItem> evidence) {
        Map<String, EvidenceItem> byLabel = new LinkedHashMap<>();
        if (evidence != null) {
            evidence.forEach(item -> byLabel.put(item.label(), item));
        }
        return byLabel;
    }
}
