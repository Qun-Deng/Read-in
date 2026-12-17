package com.readingagent.modules.chat.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.chat.generation.StreamingAnswerGenerator;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.chat.service.impl.GroundedChatStreamServiceImpl;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.citation.CitationValidator;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import com.readingagent.modules.rag.context.RagContextBuilder;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GroundedChatStreamServiceImplTest {
    private ChatSessionService chatSessions;
    private RagContextBuilder contextBuilder;
    private StreamingAnswerGenerator answerGenerator;
    private CapturingEmitter emitter;
    private GroundedChatStreamService service;
    private ChatQuestionRequest request;
    private ChatTurnVO turn;
    private ContextCitation citation;

    @BeforeEach
    void setUp() {
        chatSessions = mock(ChatSessionService.class);
        contextBuilder = mock(RagContextBuilder.class);
        answerGenerator = mock(StreamingAnswerGenerator.class);
        emitter = new CapturingEmitter();
        Executor direct = Runnable::run;
        service = new GroundedChatStreamServiceImpl(
                chatSessions, contextBuilder, answerGenerator, new CitationValidator(), direct, 5000) {
            @Override
            protected SseEmitter createEmitter() {
                return emitter;
            }
        };
        request = new ChatQuestionRequest(null, UUID.randomUUID(), "question", 10, null);
        turn = new ChatTurnVO(20L, request.requestId(),
                new ChatMessageVO(30L, "USER", "question", "COMPLETED", OffsetDateTime.now()), null);
        citation = new ContextCitation("C1", 101L, 10L, "content",
                new SourceAnchor("Chapter", 1, 0, "excerpt"));
        when(chatSessions.startTurn(10L, request)).thenReturn(turn);
    }

    @Test
    void streamsValidatedTokensAndCompletesWithStoredAnswer() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation)))
                .thenReturn(Flux.just("Grounded ", "[C1]"));
        when(chatSessions.completeTurn(eq(20L), eq(request.requestId()),
                eq("Grounded [C1]"), anyList()))
                .thenReturn(new ChatMessageVO(31L, "ASSISTANT", "Grounded [C1]",
                        "COMPLETED", OffsetDateTime.now()));

        service.start(5L, 10L, request);

        assertThat(emitter.completed).isTrue();
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:meta"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:token"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:done"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("Grounded"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("label=C1"));
        verify(chatSessions).completeTurn(20L, request.requestId(),
                "Grounded [C1]", List.of(citation));
    }

    @Test
    void chapterReviewNeverStreamsForgedCitationsSplitAcrossTokens() {
        var chapter = new ChatQuestionRequest(null, request.requestId(), "question", 10, 1);
        when(chatSessions.startTurn(10L, chapter)).thenReturn(turn);
        when(contextBuilder.build(10L, "question", 10, 1)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation)))
                .thenReturn(Flux.just("Review [", "C9", "9] then [C", "1]"));
        when(chatSessions.completeTurn(20L, request.requestId(), "Review  then [C1]", List.of(citation)))
                .thenReturn(new ChatMessageVO(31L, "ASSISTANT", "Review  then [C1]",
                        "COMPLETED", OffsetDateTime.now()));

        service.start(5L, 10L, chapter);

        assertThat(emitter.payloads).noneMatch(value -> value.contains("C9"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:done"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("label=C1"));
    }

    @Test
    void flushesATrailingLiteralBracketWhenTheModelCompletes() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation))).thenReturn(Flux.just("Symbol [C1]: ", "["));
        when(chatSessions.completeTurn(20L, request.requestId(), "Symbol [C1]: [", List.of(citation)))
                .thenReturn(new ChatMessageVO(31L, "ASSISTANT", "Symbol [C1]: [",
                        "COMPLETED", OffsetDateTime.now()));

        service.start(5L, 10L, request);

        assertThat(emitter.payloads).contains("{text=[}");
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:done"));
    }

    @Test
    void sendsAnErrorEventWhenTheModelFails() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation)))
                .thenReturn(Flux.error(new BusinessException(502, "model failed")));

        service.start(5L, 10L, request);

        assertThat(emitter.completed).isTrue();
        assertThat(emitter.payloads).anyMatch(value -> value.contains("error"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("code=502"));
        verify(chatSessions).failTurn(eq(20L), eq(request.requestId()), eq("model failed"));
        verify(chatSessions, never()).completeTurn(eq(20L), eq(request.requestId()), eq("anything"),
                anyList());
    }

    @Test
    void mapsTimeoutsToAnSseTimeoutError() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation)))
                .thenReturn(Flux.error(new TimeoutException("slow model")));

        service.start(5L, 10L, request);

        assertThat(emitter.completed).isTrue();
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:error"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("code=504"));
        verify(chatSessions).failTurn(eq(20L), eq(request.requestId()), eq("Language model request timed out"));
    }

    @Test
    void rejectsAStreamedAnswerWithoutAValidCitation() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation))).thenReturn(Flux.just("No citation"));

        service.start(5L, 10L, request);

        assertThat(emitter.completed).isTrue();
        assertThat(emitter.payloads).anyMatch(value -> value.contains("code=502"));
        verify(chatSessions).failTurn(eq(20L), eq(request.requestId()), eq("Answer did not include valid citations"));
        verify(chatSessions, never()).completeTurn(eq(20L), eq(request.requestId()),
                eq("No citation"), anyList());
    }

    @Test
    void skipsTheModelWhenNoReferencesExist() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet());
        when(chatSessions.completeTurn(eq(20L), eq(request.requestId()), eq(
                "\u5f53\u524d\u4e66\u7c4d\u4e2d\u6ca1\u6709\u627e\u5230\u53ef\u5f15\u7528\u7684\u5185\u5bb9\u3002"), eq(List.of())))
                .thenReturn(new ChatMessageVO(31L, "ASSISTANT",
                        "\u5f53\u524d\u4e66\u7c4d\u4e2d\u6ca1\u6709\u627e\u5230\u53ef\u5f15\u7528\u7684\u5185\u5bb9\u3002",
                        "COMPLETED", OffsetDateTime.now()));

        service.start(5L, 10L, request);

        assertThat(emitter.completed).isTrue();
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:meta"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:token"));
        assertThat(emitter.payloads).anyMatch(value -> value.contains("event:done"));
        verify(answerGenerator, never()).stream(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void permitIsReleasedOnceEvenWhenCompletionAndDisconnectBothArrive() {
        var released=new java.util.concurrent.atomic.AtomicInteger();
        when(contextBuilder.build(10L,"question",10,null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation))).thenReturn(Flux.error(new java.util.concurrent.TimeoutException()));
        service.start(5L,10L,request,released::incrementAndGet);
        emitter.disconnect();
        emitter.disconnect();
        assertThat(released.get()).isOne();
        verify(chatSessions).failTurn(eq(20L),eq(request.requestId()),eq("Language model request timed out"));
    }

    @Test
    void clientDisconnectCancelsTheModelSubscription() {
        AtomicBoolean cancelled = new AtomicBoolean();
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation)))
                .thenReturn(Flux.<String>never().doOnCancel(() -> cancelled.set(true)));

        service.start(5L, 10L, request);
        emitter.disconnect();

        assertThat(cancelled).isTrue();
        verify(chatSessions).failTurn(eq(20L), eq(request.requestId()), eq("Chat stream cancelled"));
        verify(chatSessions, never()).completeTurn(eq(20L), eq(request.requestId()), eq(""),
                anyList());
    }

    private ContextPacket packet(ContextCitation... citations) {
        return new ContextPacket("system", "user", List.of(citations),
                new ContextSnapshot("book_qa", 1, 10L, 10, 100,
                        List.of(), List.of(), null));
    }

    private static final class CapturingEmitter extends SseEmitter {
        private final List<String> payloads = new ArrayList<>();
        private Runnable completion = () -> { };
        private boolean completed;

        @Override
        public void send(SseEventBuilder builder) {
            builder.build().forEach(item -> payloads.add(String.valueOf(item.getData())));
        }

        @Override
        public void onCompletion(Runnable callback) {
            completion = callback;
        }

        @Override
        public void onTimeout(Runnable callback) {
        }

        @Override
        public void onError(java.util.function.Consumer<Throwable> callback) {
        }

        @Override
        public void complete() {
            completed = true;
            completion.run();
        }

        @Override
        public void completeWithError(Throwable exception) {
            completed = true;
            completion.run();
        }

        void disconnect() {
            completion.run();
        }
    }
}
