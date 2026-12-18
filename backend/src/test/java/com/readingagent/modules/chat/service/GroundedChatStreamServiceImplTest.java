package com.readingagent.modules.chat.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;
import reactor.core.publisher.Flux;
import reactor.core.scheduler.Schedulers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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
        service = service(Runnable::run);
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
    void clientDisconnectCancelsTheModelSubscription() throws Exception {
        AtomicBoolean cancelled = new AtomicBoolean();
        var subscribed = new CountDownLatch(1);
        var settlement = new AtomicReference<Thread>();
        doAnswer(call -> {
            settlement.set(Thread.currentThread());
            return null;
        }).when(chatSessions).failTurn(20L, request.requestId(), "Chat stream cancelled");
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation)))
                .thenReturn(Flux.<String>never().doOnSubscribe(s -> subscribed.countDown())
                        .doOnCancel(() -> cancelled.set(true)));

        try (var worker = Executors.newSingleThreadExecutor()) {
            service(worker).start(5L, 10L, request);
            assertThat(subscribed.await(2, TimeUnit.SECONDS)).isTrue();
            emitter.disconnect();
            assertThat(worker.submit(Thread::currentThread).get(2, TimeUnit.SECONDS)).isSameAs(settlement.get());
        }

        assertThat(cancelled).isTrue();
        verify(chatSessions).failTurn(eq(20L), eq(request.requestId()), eq("Chat stream cancelled"));
        verify(chatSessions, never()).completeTurn(eq(20L), eq(request.requestId()), eq(""),
                anyList());
    }

    @Test
    void replaysStoredAnswerAndCitationsWithoutGenerationOrSettlement() {
        var stored = new ChatMessageVO(31L, "ASSISTANT", "Stored [C1]", "COMPLETED", OffsetDateTime.now());
        when(chatSessions.startTurn(10L, request))
                .thenReturn(new ChatTurnVO(20L, request.requestId(), turn.question(), stored));
        when(chatSessions.listAnswerCitations(31L)).thenReturn(List.of(citation));

        service.start(5L, 10L, request);

        assertThat(emitter.payloads).anyMatch(s -> s.contains("event:done"))
                .anyMatch(s -> s.contains("Stored [C1]") && s.contains("label=C1"))
                .noneMatch(s -> s.contains("event:token"));
        verifyNoInteractions(answerGenerator, contextBuilder);
        verify(chatSessions, never()).completeTurn(any(), any(), any(), anyList());
        verify(chatSessions, never()).failTurn(any(), any(), any());
    }

    @Test
    void abortDuringStartSettlesOnlyTheNewTurnAndSkipsGeneration() {
        when(chatSessions.startTurn(10L, request)).thenAnswer(call -> {
            emitter.disconnect();
            return turn;
        });
        service.start(5L, 10L, request);
        verify(chatSessions).failTurn(20L, request.requestId(), "Chat stream cancelled");
        verifyNoInteractions(answerGenerator, contextBuilder);
    }

    @Test
    void emitsQueuedDeltasBeforeTruncationAndFailsOnTheWorker() {
        var settled = new AtomicReference<Thread>();
        var context = new AtomicReference<AiCallContext.Snapshot>();
        var owner = new AtomicReference<Long>();
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation))).thenReturn(Flux.just("partial ", "[C1]")
                .concatWith(Flux.error(new BusinessException(422, "truncated"))).publishOn(Schedulers.parallel(), true, 4));
        doAnswer(call -> {
            settled.set(Thread.currentThread());
            context.set(AiCallContext.current());
            owner.set(UserContext.getUserId());
            return null;
        }).when(chatSessions).failTurn(20L, request.requestId(), "truncated");
        service.start(5L, 10L, request);

        assertThat(emitter.payloads).containsSubsequence("{text=partial }", "{text=[C1]}");
        assertThat(emitter.payloads).anyMatch(s -> s.contains("code=422")).noneMatch(s -> s.contains("event:done"));
        assertThat(emitter.tokenSender).isSameAs(Thread.currentThread());
        assertThat(settled.get()).isSameAs(Thread.currentThread());
        assertThat(context.get().requestId()).isEqualTo(request.requestId());
        assertThat(owner.get()).isEqualTo(5L);
        verify(chatSessions, never()).completeTurn(any(), any(), any(), anyList());
    }

    @Test
    void disconnectInsideCommitDoesNotFailACommittedTurn() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.stream(packet(citation))).thenReturn(Flux.just("Answer [C1]").publishOn(Schedulers.parallel()));
        var committed = new AtomicReference<Thread>();
        when(chatSessions.completeTurn(20L, request.requestId(), "Answer [C1]", List.of(citation))).thenAnswer(call -> {
            committed.set(Thread.currentThread());
            emitter.disconnect();
            return new ChatMessageVO(31L, "ASSISTANT", "Answer [C1]", "COMPLETED", OffsetDateTime.now());
        });
        service.start(5L, 10L, request);
        assertThat(committed.get()).isSameAs(Thread.currentThread());
        verify(chatSessions, never()).failTurn(any(), any(), any());
    }

    private GroundedChatStreamService service(Executor executor) {
        return new GroundedChatStreamServiceImpl(
                chatSessions, contextBuilder, answerGenerator, new CitationValidator(), executor, 5000) {
            @Override protected SseEmitter createEmitter() { return emitter; }
        };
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
        private Thread tokenSender;

        @Override
        public void send(SseEventBuilder builder) {
            builder.build().forEach(item -> {
                String data = String.valueOf(item.getData());
                if (data.contains("event:token")) tokenSender = Thread.currentThread();
                payloads.add(data);
            });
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
