package com.readingagent.modules.assistant.agent;

import com.readingagent.modules.assistant.model.EvidenceItem;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Keeps citation markers that point at real evidence, drops invented ones, and lists what was cited. */
public final class CitationFilter {
    private static final Pattern MARKER = Pattern.compile("\\[([CNR][1-9][0-9]{0,3})]");

    public record Result(String text, List<EvidenceItem> cited) {
    }

    private CitationFilter() {
    }

    public static Result apply(String answer, List<EvidenceItem> evidence) {
        Map<String, EvidenceItem> byLabel = new LinkedHashMap<>();
        evidence.forEach(item -> byLabel.put(item.label(), item));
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
}
