package com.readingagent.modules.chat.generation;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SpringAiStreamingAnswerGeneratorTest {
    private ChatClient chatClient;
    private ChatClient.ChatClientRequestSpec requestSpec;
    private ChatClient.StreamResponseSpec responseSpec;
    private SpringAiStreamingAnswerGenerator generator;

    @BeforeEach
    void setUp() {
        chatClient = mock(ChatClient.class);
        requestSpec = mock(ChatClient.ChatClientRequestSpec.class);
        responseSpec = mock(ChatClient.StreamResponseSpec.class);
        ChatClient.Builder builder = mock(ChatClient.Builder.class);
        when(builder.build()).thenReturn(chatClient);
        generator = new SpringAiStreamingAnswerGenerator(Optional.of(builder));
    }

    @Test
    void streamsContentWithTheSamePromptContract() {
        ContextPacket packet = packet();
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(packet.systemPrompt())).thenReturn(requestSpec);
        when(requestSpec.user(packet.userPrompt())).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(responseSpec);
        when(responseSpec.content()).thenReturn(Flux.just("Grounded ", "[C1]"));

        assertThat(generator.stream(packet).collectList().block())
                .containsExactly("Grounded ", "[C1]");
    }

    @Test
    void returnsServiceUnavailableWhenNoChatClientIsConfigured() {
        generator = new SpringAiStreamingAnswerGenerator(Optional.empty());
        assertThatThrownBy(() -> generator.stream(packet()).blockFirst())
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(503));
    }

    @Test
    void rejectsAnEmptyModelStream() {
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(org.mockito.ArgumentMatchers.anyString())).thenReturn(requestSpec);
        when(requestSpec.user(org.mockito.ArgumentMatchers.anyString())).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(responseSpec);
        when(responseSpec.content()).thenReturn(Flux.empty());

        assertThatThrownBy(() -> generator.stream(packet()).blockFirst())
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(502));
    }

    @Test
    void mapsProviderExceptionsWithoutLeakingDetails() {
        when(chatClient.prompt()).thenThrow(new IllegalStateException("sensitive provider detail"));

        assertThatThrownBy(() -> generator.stream(packet()).blockFirst())
                .isInstanceOfSatisfying(BusinessException.class, exception -> {
                    assertThat(exception.getCode()).isEqualTo(502);
                    assertThat(exception.getMessage()).isEqualTo("Language model request failed");
                });
    }

    private ContextPacket packet() {
        return new ContextPacket("system", "user", List.of(),
                new ContextSnapshot("book_qa", 1, 10L, null, 10,
                        List.of(), List.of(), null));
    }
}
