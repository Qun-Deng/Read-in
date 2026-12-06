package com.readingagent.modules.rag.citation;

import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ContextPacket;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

@Component
public class CitationValidator {
    private static final Pattern CITATION = Pattern.compile("\\[(C\\d+)]");
    private static final Pattern PARTIAL = Pattern.compile("\\[(?:C\\d*)?\\z");

    // Model tokens may split a citation anywhere, including just after '['.
    public String drainCompleteText(ContextPacket packet, StringBuilder pending) {
        Matcher suffix = PARTIAL.matcher(pending);
        int end = suffix.find() ? suffix.start() : pending.length();
        String text = pending.substring(0, end);
        pending.delete(0, end);
        return text.indexOf('[') < 0 ? text : validate(packet, text).text();
    }

    public ValidatedAnswer validate(ContextPacket packet, String answer) {
        Map<String, ContextCitation> allowed = new LinkedHashMap<>();
        packet.citations().forEach(citation -> allowed.put(citation.citationId(), citation));
        LinkedHashSet<ContextCitation> cited = new LinkedHashSet<>();
        Matcher matcher = CITATION.matcher(answer == null ? "" : answer);
        StringBuilder sanitized = new StringBuilder();
        while (matcher.find()) {
            ContextCitation citation = allowed.get(matcher.group(1));
            String replacement = "";
            if (citation != null) {
                cited.add(citation);
                replacement = matcher.group();
            }
            matcher.appendReplacement(sanitized, replacement);
        }
        matcher.appendTail(sanitized);
        return new ValidatedAnswer(sanitized.toString(), cited.stream().toList());
    }
}
