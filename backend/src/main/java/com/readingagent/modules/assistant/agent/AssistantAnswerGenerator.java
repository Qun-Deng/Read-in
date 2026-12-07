package com.readingagent.modules.assistant.agent;

import com.readingagent.modules.assistant.model.AssistantContext;
import com.readingagent.modules.assistant.model.HistoryMessage;
import java.util.List;
import reactor.core.publisher.Flux;

public interface AssistantAnswerGenerator {
    Flux<String> stream(String question, List<HistoryMessage> history, AssistantContext context);
}
