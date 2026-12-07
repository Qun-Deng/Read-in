package com.readingagent.modules.assistant.agent;

import com.readingagent.modules.assistant.model.AssistantPlan;
import com.readingagent.modules.assistant.model.HistoryMessage;
import java.util.List;

public interface AssistantPlanner {
    AssistantPlan plan(String question, List<HistoryMessage> history);
}
