package com.readingagent.modules.chat.generation;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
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
        when(responseSpec.chatResponse()).thenReturn(Flux.just(chunk("Grounded ", ""), chunk("[C1]", "stop")));

        assertThat(generator.stream(packet).collectList().block())
                .containsExactly("Grounded ", "[C1]");
    }

    @ParameterizedTest
    @ValueSource(strings = {"LENGTH", "max_tokens", "max_output_tokens"})
    void preservesFinalDeltaButRejectsProviderLengthStops(String reason) {
        var packet = packet();
        when(chatClient.prompt()).thenReturn(requestSpec);
        when(requestSpec.system(packet.systemPrompt())).thenReturn(requestSpec);
        when(requestSpec.user(packet.userPrompt())).thenReturn(requestSpec);
        when(requestSpec.stream()).thenReturn(responseSpec);
        when(responseSpec.chatResponse()).thenReturn(Flux.just(chunk("Partial ", ""), chunk("[C1]", reason)));
        var tokens = new ArrayList<String>();
        assertThatThrownBy(() -> generator.stream(packet).doOnNext(tokens::add).blockLast())
                .isInstanceOfSatisfying(BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(422));
        assertThat(tokens).containsExactly("Partial ", "[C1]");
    }

    private ChatResponse chunk(String text, String reason) {
        var metadata = ChatGenerationMetadata.builder().finishReason(reason).build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text), metadata)));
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
        when(responseSpec.chatResponse()).thenReturn(Flux.empty());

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
