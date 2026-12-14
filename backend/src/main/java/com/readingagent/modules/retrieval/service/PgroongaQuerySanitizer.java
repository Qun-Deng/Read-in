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

    // Long, unsegmented questions rarely occur verbatim. Keep the phrase, then supply
    // bounded overlapping Han bigrams as recall hints, not as a new embedding query.
    public static String expandedPassageQuery(String raw) {
        String phrase = toQuery(raw);
        if (phrase.isEmpty()) return phrase;
        Set<String> terms = new LinkedHashSet<>(List.of(phrase.split(" OR ")));
        for (String part : List.copyOf(terms)) {
            int[] chars = part.codePoints().toArray();
            if (chars.length < 5) continue;
            for (int i = 0; i + 1 < chars.length && terms.size() < MAX_TERMS; i++) {
                if (Character.UnicodeScript.of(chars[i]) != Character.UnicodeScript.HAN
                        || Character.UnicodeScript.of(chars[i + 1]) != Character.UnicodeScript.HAN) continue;
                String pair = new String(chars, i, 2);
                if (!QUESTION_WORDS.contains(pair)) terms.add(pair);
            }
        }
        return String.join(" OR ", terms);
    }

    private static final Set<String> QUESTION_WORDS = Set.of(
            "什么", "怎么", "哪本", "本书", "书中", "书里", "哪里", "哪儿", "如何", "为何", "为什", "哪些", "怎样", "多少", "的是", "时候");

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
