package com.readingagent.modules.assistant.agent;

import java.util.Optional;

/** Generates a concise title summarizing the first turn of a 伴读助手 conversation. */
public interface AssistantSessionTitleGenerator {
    Optional<String> generateTitle(String question, String answer);
}
