package com.readingagent.modules.readingagent.model;

import java.util.List;

/** A turn-local description of the question, never a source of facts or permissions. */
public record QueryFrame(String original, String standalone, List<String> subjects, String anchor,
                  Relation relation, List<Need> needs, EventTarget event) {
    // Search constraints, not evidence: a name in the prior turn need not be the affected party.
    public record EventTarget(String affected, String exclude) {
        public static final EventTarget EMPTY = new EventTarget("", "");
    }

    public QueryFrame(String original, String standalone, List<String> subjects, String anchor,
                      Relation relation, List<Need> needs) {
        this(original, standalone, subjects, anchor, relation, needs, EventTarget.EMPTY);
    }

    public boolean temporal() {
        return relation == Relation.AFTER || relation == Relation.BEFORE || relation == Relation.DISTINCT_EVENT;
    }

    public enum Relation { DIRECT, FIRST_MENTION, BEFORE, AFTER, DISTINCT_EVENT, ATTRIBUTION, CONDITION, COMPARISON, INTERPRETATION, AMBIGUOUS }
    public record Need(String aspect, String query, String alternate) {}

    public QueryFrame {
        subjects = List.copyOf(subjects);
        needs = List.copyOf(needs);
    }

    public static QueryFrame direct(String question) {
        return new QueryFrame(question, question, List.of(), "", Relation.DIRECT,
                List.of(new Need(question, question, "")));
    }
}
