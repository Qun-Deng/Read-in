package com.readingagent.modules.chat.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.chat.generation.AnswerGenerator;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.chat.model.vo.GroundedAnswerVO;
import com.readingagent.modules.chat.service.impl.GroundedChatServiceImpl;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.citation.CitationValidator;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import com.readingagent.modules.rag.context.ConversationMessage;
import com.readingagent.modules.rag.context.RagContextBuilder;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GroundedChatServiceImplTest {
    private ChatSessionService chatSessions;
    private RagContextBuilder contextBuilder;
    private AnswerGenerator answerGenerator;
    private GroundedChatService service;
    private ChatQuestionRequest request;
    private ChatTurnVO turn;
    private ContextCitation citation;

    @BeforeEach
    void setUp() {
        chatSessions = mock(ChatSessionService.class);
        contextBuilder = mock(RagContextBuilder.class);
        answerGenerator = mock(AnswerGenerator.class);
        service = new GroundedChatServiceImpl(
                chatSessions, contextBuilder, answerGenerator, new CitationValidator());
        request = new ChatQuestionRequest(null, UUID.randomUUID(), "question", 10, null);
        turn = new ChatTurnVO(20L, request.requestId(),
                new ChatMessageVO(30L, "USER", "question", "COMPLETED", OffsetDateTime.now()), null);
        citation = new ContextCitation("C1", 101L, 10L, "content",
                new SourceAnchor("Chapter", 1, 0, "excerpt"));
        when(chatSessions.startTurn(10L, request)).thenReturn(turn);
    }

    @Test
    void generatesValidatesAndPersistsAGroundedAnswer() {
        ContextPacket packet = packet(citation);
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet);
        when(answerGenerator.generate(packet)).thenReturn("Supported [C1] forged [C9]");
        when(chatSessions.completeTurn(eq(20L), eq(request.requestId()),
                eq("Supported [C1] forged "), anyList()))
                .thenReturn(new ChatMessageVO(31L, "ASSISTANT", "Supported [C1] forged",
                        "COMPLETED", OffsetDateTime.now()));

        GroundedAnswerVO answer = service.ask(10L, request);

        assertThat(answer.answer()).isEqualTo("Supported [C1] forged");
        assertThat(answer.citations()).extracting(citation -> citation.chunkId()).containsExactly(101L);
        verify(chatSessions).completeTurn(20L, request.requestId(),
                "Supported [C1] forged ", List.of(citation));
    }

    @Test
    void skipsTheModelWhenRetrievalHasNoCitations() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet());
        when(chatSessions.completeTurn(eq(20L), eq(request.requestId()), any(), eq(List.of())))
                .thenReturn(new ChatMessageVO(31L, "ASSISTANT",
                        "\u5f53\u524d\u4e66\u7c4d\u4e2d\u6ca1\u6709\u627e\u5230\u53ef\u5f15\u7528\u7684\u5185\u5bb9\u3002",
                        "COMPLETED", OffsetDateTime.now()));

        GroundedAnswerVO answer = service.ask(10L, request);

        assertThat(answer.citations()).isEmpty();
        verify(answerGenerator, never()).generate(any());
    }

    @Test
    void rejectsAnswersWithoutAValidCitation() {
        when(contextBuilder.build(10L, "question", 10, null)).thenReturn(packet(citation));
        when(answerGenerator.generate(any())).thenReturn("Unsupported [C9]");

        assertThatThrownBy(() -> service.ask(10L, request))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(502));
        verify(chatSessions).failTurn(eq(20L), eq(request.requestId()), eq("Answer did not include valid citations"));
        verify(chatSessions, never()).completeTurn(any(), any(), any(), anyList());
    }

    @Test
    void returnsAnExistingCompletedTurnWithoutCallingTheModel() {
        ChatMessageVO existing = new ChatMessageVO(31L, "ASSISTANT", "Existing [C1]",
                "COMPLETED", OffsetDateTime.now());
        when(chatSessions.startTurn(10L, request))
                .thenReturn(new ChatTurnVO(20L, request.requestId(), turn.question(), existing));
        when(chatSessions.listAnswerCitations(31L)).thenReturn(List.of(citation));

        GroundedAnswerVO answer = service.ask(10L, request);

        assertThat(answer.answer()).isEqualTo("Existing [C1]");
        verify(contextBuilder, never()).build(any(), any(), any(), any());
        verify(answerGenerator, never()).generate(any());
    }

    @Test
    void includesRecentConversationHistoryForFollowUpQuestions() {
        List<ConversationMessage> history = List.of(
                new ConversationMessage("USER", "Earlier question"),
                new ConversationMessage("ASSISTANT", "Earlier answer [C1]"));
        ContextPacket packet = packet(citation);
        when(chatSessions.recentCompletedMessages(20L, 30L, 4)).thenReturn(history);
        when(contextBuilder.build(10L, "question", 10, null, history)).thenReturn(packet);
        when(answerGenerator.generate(packet)).thenReturn("Follow-up answer [C1]");
        when(chatSessions.completeTurn(eq(20L), eq(request.requestId()),
                eq("Follow-up answer [C1]"), anyList()))
                .thenReturn(new ChatMessageVO(31L, "ASSISTANT", "Follow-up answer [C1]",
                        "COMPLETED", OffsetDateTime.now()));

        GroundedAnswerVO answer = service.ask(10L, request);

        assertThat(answer.answer()).isEqualTo("Follow-up answer [C1]");
        verify(contextBuilder).build(10L, "question", 10, null, history);
    }

    private ContextPacket packet(ContextCitation... citations) {
        return new ContextPacket("system", "user", List.of(citations),
                new ContextSnapshot("book_qa", 1, 10L, 10, 100,
                        List.of(), List.of(), null));
    }
}
