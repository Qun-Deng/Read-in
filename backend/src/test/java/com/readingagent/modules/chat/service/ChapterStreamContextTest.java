package com.readingagent.modules.chat.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.chat.service.impl.GroundedChatStreamServiceImpl;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.citation.CitationValidator;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.RagContextBuilder;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import reactor.core.publisher.Flux;

@ExtendWith(OutputCaptureExtension.class)
class ChapterStreamContextTest {
    @Test
    void attributesDeferredModelCallToChapterWithoutInventingARun(CapturedOutput output) {
        var store = mock(ChatSessionService.class);
        var builder = mock(RagContextBuilder.class);
        var request = new ChatQuestionRequest(null, UUID.randomUUID(), "private question", 4, 2);
        var question = new ChatMessageVO(9L, "USER", request.question(), "COMPLETED", OffsetDateTime.now());
        when(store.startTurn(7L, request)).thenReturn(new ChatTurnVO(8L, request.requestId(), question, null));
        var citation = new ContextCitation("C1", 1L, 7L, "private text", new SourceAnchor("chapter", 2, 0, "excerpt"));
        when(builder.build(7L, request.question(), 4, 2))
                .thenReturn(new ContextPacket("system", "user", List.of(citation), null));
        var observed = new AtomicReference<AiCallContext.Snapshot>();
        var service = new GroundedChatStreamServiceImpl(store, builder, packet -> Flux.defer(() -> {
            observed.set(AiCallContext.current());
            return Flux.error(new TimeoutException("private provider message"));
        }), new CitationValidator(), Runnable::run, 5000);
        service.start(3L, 7L, request);
        assertThat(observed.get().requestId()).isEqualTo(request.requestId());
        assertThat(observed.get().sessionId()).isEqualTo(8L);
        assertThat(observed.get().runId()).isNull();
        assertThat(AiCallContext.currentOrNull()).isNull();
        assertThat(output.getOut()).contains("chain=CHAPTER_REVIEW", "outcome=MODEL_TIMEOUT", "code=504")
                .doesNotContain("private");
    }
}
