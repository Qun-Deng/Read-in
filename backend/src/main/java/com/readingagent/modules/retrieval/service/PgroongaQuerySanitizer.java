package com.readingagent.modules.retrieval.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Sanitizes raw user queries into safe PGroonga {@code &@~} web-search query strings.
 * Strips Groonga syntax operators so arbitrary reader input never triggers query parse errors,
 * and joins multi-term input with {@code OR} so partial matches still recall while PGroonga
 * ranks passages matching more terms highest.
 */
public final class PgroongaQuerySanitizer {
    private static final int MAX_TERMS = 12;
    private static final int MAX_TERM_LENGTH = 80;
    private static final Pattern UNSAFE_AND_PUNCT = Pattern.compile(
            "[\"'`()\\[\\]{}<>\\\\+\\-*:/|~!@#$%^&=?？！，,。；;：、（）【】《》「」『』“”‘’]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private PgroongaQuerySanitizer() {
    }

    public static String toQuery(String raw) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        String cleaned = UNSAFE_AND_PUNCT.matcher(raw.trim()).replaceAll(" ");
        String[] parts = WHITESPACE.split(cleaned.trim());
        Set<String> terms = new LinkedHashSet<>();
        for (String part : parts) {
            if (part.isBlank() || "OR".equalsIgnoreCase(part) || "AND".equalsIgnoreCase(part)) {
                continue;
            }
            String bounded = part.length() <= MAX_TERM_LENGTH ? part : part.substring(0, MAX_TERM_LENGTH);
            terms.add(bounded);
            if (terms.size() >= MAX_TERMS) {
                break;
            }
        }
        if (terms.isEmpty()) {
            return "";
        }
        List<String> list = new ArrayList<>(terms);
        return list.size() == 1 ? list.getFirst() : String.join(" OR ", list);
    }
}
