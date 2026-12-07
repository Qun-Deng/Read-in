package com.readingagent.modules.graph.concept;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;

/** Turns extracted concept names into a stable per-reader key ("意志 自由" and "意志自由" match). */
public final class ConceptNormalizer {
    public static final int MAX_LENGTH = 32;

    private ConceptNormalizer() {
    }

    /** Display form: NFKC, collapsed whitespace, no surrounding quotes or punctuation. */
    public static Optional<String> displayName(String raw) {
        if (raw == null) {
            return Optional.empty();
        }
        String value = Normalizer.normalize(raw, Normalizer.Form.NFKC)
                .replaceAll("\\s+", " ")
                .replaceAll("^[\\p{P}\\p{S}\\s]+|[\\p{P}\\p{S}\\s]+$", "")
                .strip();
        if (value.isEmpty() || value.codePointCount(0, value.length()) > MAX_LENGTH) {
            return Optional.empty();
        }
        return Optional.of(value);
    }

    /** Matching key: lower case, letters and digits only. */
    public static String key(String displayName) {
        return displayName.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }
}
