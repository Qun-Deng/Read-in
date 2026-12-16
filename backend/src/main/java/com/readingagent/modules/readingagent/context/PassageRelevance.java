package com.readingagent.modules.readingagent.context;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Lightweight tie-breaker over already authorized candidates. Never an answerability test. */
public final class PassageRelevance {
    private static final Pattern WORD = Pattern.compile("[\\p{IsHan}]+|[a-z0-9_-]{2,}");
    private final String query;
    private final Set<String> terms = new HashSet<>();

    public PassageRelevance(String question) {
        query = question == null ? "" : question.strip().toLowerCase(Locale.ROOT);
        var matcher = WORD.matcher(query);
        while (matcher.find() && terms.size() < 96) {
            String word = matcher.group();
            if (!Character.isIdeographic(word.codePointAt(0))) {
                terms.add(word);
                continue;
            }
            for (int i = 1; i < word.length() && terms.size() < 96; i++) {
                terms.add(word.substring(i - 1, i + 1));
            }
        }
    }

    public int score(String content) {
        String text = content.toLowerCase(Locale.ROOT);
        if (!query.isEmpty() && text.contains(query)) return 100;
        int hits = 0;
        for (String term : terms) if (text.contains(term)) hits++;
        return hits;
    }
}
