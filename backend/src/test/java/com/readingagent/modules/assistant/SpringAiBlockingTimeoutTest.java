package com.readingagent.modules.assistant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.assistant.agent.SpringAiAssistantPlanner;
import com.readingagent.modules.chat.generation.SpringAiAnswerGenerator;
import com.readingagent.modules.echo.judge.SpringAiEchoRelationJudge;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoCandidateType;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import com.readingagent.modules.graph.concept.SpringAiConceptExtractor;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

class SpringAiBlockingTimeoutTest {
    private static ChatClient.Builder slowBuilder() {
        ChatClient chatClient = mock(ChatClient.class);
        ChatClient.ChatClientRequestSpec request = mock(ChatClient.ChatClientRequestSpec.class);
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        when(builder.build()).thenReturn(chatClient);
        when(chatClient.prompt()).thenReturn(request);
        when(request.system(anyString())).thenReturn(request);
        when(request.user(anyString())).thenReturn(request);
        when(request.call()).thenAnswer(invocation -> {
            Thread.sleep(600);
            return mock(ChatClient.CallResponseSpec.class);
        });
        return builder;
    }

    @Test
    void plannerTimesOutWith504InsteadOfHanging() {
        SpringAiAssistantPlanner planner = new SpringAiAssistantPlanner(
                Optional.of(slowBuilder()), new ObjectMapper(), Optional.empty(), 150L);

        assertThatThrownBy(() -> planner.plan("这两本书的孤独观有何区别？", List.of()))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(504);
                    assertThat(exception.getMessage()).contains("timed out");
                });
    }

    @Test
    void answerGeneratorTimesOutWith504InsteadOfHanging() {
        SpringAiAnswerGenerator generator = new SpringAiAnswerGenerator(Optional.of(slowBuilder()), 150L);
        ContextPacket packet = new ContextPacket("sys", "usr", List.of(),
                new ContextSnapshot("book_qa", 1, 1L, null, 1, List.of(), List.of(), null));

        assertThatThrownBy(() -> generator.generate(packet))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(504);
                    assertThat(exception.getMessage()).contains("timed out");
                });
    }

    @Test
    void echoJudgeTimesOutWith504InsteadOfHanging() {
        SpringAiEchoRelationJudge judge = new SpringAiEchoRelationJudge(
                Optional.of(slowBuilder()), new ObjectMapper(), 150L);
        SourceNoteEvidence source = new SourceNoteEvidence(1L, 2L, "Book A", "cfi", "Ch 1", "quote", "note");
        EchoCandidate candidate = new EchoCandidate(
                "NOTE:3", EchoCandidateType.NOTE, 3L, 4L, "Book B", "cfi2", "Ch 2", null, "q", "n");

        assertThatThrownBy(() -> judge.judge(source, List.of(candidate), 3))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(504);
                    assertThat(exception.getMessage()).contains("timed out");
                });
    }

    @Test
    void conceptExtractorTimesOutWith504InsteadOfHanging() {
        SpringAiConceptExtractor extractor = new SpringAiConceptExtractor(Optional.of(slowBuilder()), 150L);

        assertThatThrownBy(() -> extractor.extract("孤独是一种主动选择的状态", 5))
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(504);
                    assertThat(exception.getMessage()).contains("timed out");
                });
    }
}
