package com.readingagent.modules.graph.community;

import java.util.List;

/** Generates a concise theme title and cross-book synthesis summary for one concept community. */
public interface CommunitySummarizer {

    record SummaryInput(
            List<String> concepts,
            List<String> bookTitles,
            List<String> linkExplanations,
            List<String> sampleNotes) {
    }

    record CommunitySummary(String title, String summary) {
    }

    CommunitySummary summarize(SummaryInput input);
}
