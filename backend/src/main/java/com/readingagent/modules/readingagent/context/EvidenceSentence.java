package com.readingagent.modules.readingagent.context;

import com.readingagent.modules.assistant.model.EvidenceItem;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Turn-local identifiers are allocated only after scope filtering and visible-prefix clipping. */
public record EvidenceSentence(String id, String label, int start, int end, String text) {
    private static final Pattern END = Pattern.compile("[。！？；!?]+[”’」』]*|\\R+|\\.(?=\\s+|$)");

    public static List<EvidenceSentence> split(EvidenceItem item) {
        if (item.type() != EvidenceItem.EvidenceType.PASSAGE || item.chunkId() == null) return List.of();
        var result = new ArrayList<EvidenceSentence>();
        String source = item.text();
        var stops = END.matcher(source);
        int start = 0;
        while (start < source.length()) {
            int stop = stops.find() ? stops.end() : source.length();
            while (start < stop) {
                int end = Math.min(stop, start + 240);
                if (end < stop) {
                    int comma = Math.max(source.lastIndexOf('，', end-1), source.lastIndexOf(',', end-1));
                    if (comma > start + 100) end = comma + 1;
                    if (Character.isLowSurrogate(source.charAt(end))) end--;
                }
                String part = source.substring(start, end);
                if (!part.isBlank()) {
                    result.add(new EvidenceSentence(item.label()+":S"+(result.size()+1), item.label(), start, end, part));
                }
                start = end;
            }
        }
        return List.copyOf(result);
    }
}
