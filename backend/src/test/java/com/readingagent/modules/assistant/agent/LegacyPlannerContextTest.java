package com.readingagent.modules.assistant.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;

class LegacyPlannerContextTest {
    @Test
    void carriesTheOriginalReaderAndRunOntoThePlannerWorker() {
        var model = mock(ChatModel.class);
        var reader = new AtomicReference<Long>();
        var call = new AtomicReference<AiCallContext.Snapshot>();
        when(model.call(any(Prompt.class))).thenAnswer(invocation -> {
            reader.set(UserContext.getUserId());
            call.set(AiCallContext.currentOrNull());
            return new ChatResponse(List.of(new Generation(
                    new AssistantMessage("{\"tools\":[],\"proposeReplan\":false}"))));
        });
        var planner = new SpringAiAssistantPlanner(Optional.of(ChatClient.builder(model)), new ObjectMapper());
        var context = AiCallContext.Snapshot.empty().withRun(11L, 12L, UUID.randomUUID());
        UserContext.runAs(7L, () -> AiCallContext.runWith(context, () -> planner.plan("hello", List.of())));
        assertThat(reader.get()).isEqualTo(7L);
        assertThat(call.get()).isEqualTo(context);
    }
}
