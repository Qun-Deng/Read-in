package com.readingagent.modules.graph.concept;

import java.util.List;

public interface ConceptExtractor {
    /** Returns at most {@code max} short concept names the text is about; empty when nothing stands out. */
    List<String> extract(String text, int max);
}
