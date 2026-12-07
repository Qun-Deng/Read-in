package com.readingagent.modules.graph.index;

/** A note or reflection was created or changed and should be (re)indexed for concepts. */
public record KnowledgeSourceSavedEvent(String eventKey, KnowledgeSourceType sourceType, Long refId, Long userId) {
    public static final String EVENT_TYPE = "KNOWLEDGE_SOURCE_SAVED";
}
