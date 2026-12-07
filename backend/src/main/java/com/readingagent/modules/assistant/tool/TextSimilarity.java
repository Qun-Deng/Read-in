package com.readingagent.modules.assistant.tool;

import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Character-bigram Jaccard similarity: language-agnostic, good enough to rank a reader's own notes. */
public final class TextSimilarity {
    private TextSimilarity() {
    }

    public static String normalize(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    public static double score(String query, String text) {
        String left = normalize(query);
        String right = normalize(text);
        Set<String> leftPairs = pairs(left);
        Set<String> rightPairs = pairs(right);
        if (leftPairs.isEmpty() || rightPairs.isEmpty()) {
            return 0;
        }
        Set<String> intersection = new HashSet<>(leftPairs);
        intersection.retainAll(rightPairs);
        // Containment rather than Jaccard: a short query fully inside a long note is a strong match.
        double containment = (double) intersection.size() / leftPairs.size();
        return right.contains(left) ? Math.max(containment, 1.0) : containment;
    }

    private static Set<String> pairs(String value) {
        Set<String> pairs = new HashSet<>();
        for (int index = 0; index + 1 < value.length(); index++) {
            pairs.add(value.substring(index, index + 2));
        }
        if (pairs.isEmpty() && !value.isEmpty()) {
            pairs.add(value);
        }
        return pairs;
    }
}
