package com.readingagent.modules.chat.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.book.model.entity.Book;
import com.readingagent.modules.agent.graph.AgentRunVO.AgentRunStepVO;
import com.readingagent.modules.agent.graph.AgentTraceQueryService;
import com.readingagent.modules.chat.mapper.ChatMessageCitationMapper;
import com.readingagent.modules.chat.mapper.ChatMessageMapper;
import com.readingagent.modules.chat.mapper.ChatSessionMapper;
import com.readingagent.modules.chat.model.ChatMessageStatus;
import com.readingagent.modules.chat.model.ChatRole;
import com.readingagent.modules.chat.model.dto.ChatQuestionRequest;
import com.readingagent.modules.chat.model.entity.ChatMessage;
import com.readingagent.modules.chat.model.entity.ChatMessageCitation;
import com.readingagent.modules.chat.model.entity.ChatSession;
import com.readingagent.modules.chat.model.vo.ChatCitationVO;
import com.readingagent.modules.chat.model.vo.ChatConversationVO;
import com.readingagent.modules.chat.model.vo.ChatMessageDetailVO;
import com.readingagent.modules.chat.model.vo.ChatMessageVO;
import com.readingagent.modules.chat.model.vo.ChatSessionSummaryVO;
import com.readingagent.modules.chat.model.vo.ChatTurnVO;
import com.readingagent.modules.chat.service.ChatSessionService;
import com.readingagent.modules.pipeline.chunk.entity.BookChunk;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ConversationMessage;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChatSessionServiceImpl implements ChatSessionService {
    private static final int MAX_QUESTION_LENGTH = 4000;
    private static final int MAX_ANSWER_LENGTH = 100000;
    private static final String BOOK_NOT_FOUND_MESSAGE = "\u4e66\u7c4d\u4e0d\u5b58\u5728";

    private final BookMapper bookMapper;
    private final BookChunkMapper chunkMapper;
    private final ChatSessionMapper sessionMapper;
    private final ChatMessageMapper messageMapper;
    private final ChatMessageCitationMapper citationMapper;
    private final ObjectMapper objectMapper;
    private AgentTraceQueryService traceQueryService;

    @Autowired(required = false)
    public void setTraceQueryService(AgentTraceQueryService traceQueryService) {
        this.traceQueryService = traceQueryService;
    }

    public ChatSessionServiceImpl(
            BookMapper bookMapper,
            BookChunkMapper chunkMapper,
            ChatSessionMapper sessionMapper,
            ChatMessageMapper messageMapper,
            ChatMessageCitationMapper citationMapper,
            ObjectMapper objectMapper) {
        this.bookMapper = bookMapper;
        this.chunkMapper = chunkMapper;
        this.sessionMapper = sessionMapper;
        this.messageMapper = messageMapper;
        this.citationMapper = citationMapper;
        this.objectMapper = objectMapper;
    }

    @Override
    @Transactional
    public ChatTurnVO startTurn(Long bookId, ChatQuestionRequest request) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        Long sessionId = request.sessionId();
        UUID requestId = request.requestId();
        String normalizedQuestion = normalizeQuestion(request.question());
        if (requestId == null) {
            throw new BusinessException("requestId is required");
        }

        ChatMessage existingQuestion = findMessage(userId, requestId, ChatRole.USER);
        if (existingQuestion != null) {
            return reuseOrReclaimTurn(userId, bookId, sessionId, request, normalizedQuestion, existingQuestion);
        }

        ChatSession session = sessionId == null
                ? createSession(userId, bookId)
                : requireOwnedSession(userId, bookId, sessionId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Long insertedQuestionId = messageMapper.insertUserMessageIfAbsent(
                session.getId(), userId, requestId,
                request.reviewSpineIndex(), request.maxChunkIndex(), normalizedQuestion, now);
        if (insertedQuestionId == null) {
            if (sessionId == null) {
                sessionMapper.delete(Wrappers.<ChatSession>lambdaQuery()
                        .eq(ChatSession::getId, session.getId())
                        .eq(ChatSession::getUserId, userId));
            }
            ChatMessage racedQuestion = findMessage(userId, requestId, ChatRole.USER);
            if (racedQuestion == null) {
                throw new BusinessException(409, "requestId was already used for another turn");
            }
            return reuseOrReclaimTurn(userId, bookId, sessionId, request, normalizedQuestion, racedQuestion);
        }

        ChatMessage message = new ChatMessage();
        message.setId(insertedQuestionId);
        message.setSessionId(session.getId());
        message.setUserId(userId);
        message.setRequestId(requestId);
        message.setRole(ChatRole.USER.name());
        message.setReviewSpineIndex(request.reviewSpineIndex());
        message.setMaxChunkIndex(request.maxChunkIndex());
        message.setContent(normalizedQuestion);
        message.setStatus(ChatMessageStatus.COMPLETED.name());
        message.setCreatedAt(now);
        message.setUpdatedAt(now);

        messageMapper.insertPendingAssistantIfAbsent(session.getId(), userId, requestId, now);
        touchSession(userId, session.getId(), now);
        session.setUpdatedAt(now);
        return new ChatTurnVO(session.getId(), requestId, ChatMessageVO.from(message), null);
    }

    @Override
    @Transactional
    public void deleteSession(Long bookId, Long sessionId) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        ChatSession session = requireOwnedSession(userId, bookId, sessionId);
        // Messages and citation rows cascade from the session.
        sessionMapper.deleteById(session.getId());
    }

    @Override
    @Transactional
    public void failTurn(Long sessionId, UUID requestId, String errorMessage) {
        if (sessionId == null || requestId == null) {
            return;
        }
        Long userId = currentUserId();
        String message = (errorMessage == null || errorMessage.isBlank())
                ? "Chat turn failed" : errorMessage.trim();
        if (message.length() > 500) {
            message = message.substring(0, 500);
        }
        messageMapper.update(null, Wrappers.<ChatMessage>lambdaUpdate()
                .eq(ChatMessage::getUserId, userId)
                .eq(ChatMessage::getSessionId, sessionId)
                .eq(ChatMessage::getRequestId, requestId)
                .eq(ChatMessage::getRole, ChatRole.ASSISTANT.name())
                .eq(ChatMessage::getStatus, ChatMessageStatus.PENDING.name())
                .set(ChatMessage::getStatus, ChatMessageStatus.FAILED.name())
                .set(ChatMessage::getErrorMessage, message)
                .set(ChatMessage::getUpdatedAt, OffsetDateTime.now(ZoneOffset.UTC)));
    }

    @Override
    @Transactional
    public ChatMessageVO completeTurn(
            Long sessionId,
            UUID requestId,
            String answer,
            List<ContextCitation> citations) {
        Long userId = currentUserId();
        ChatSession session = requireOwnedSession(userId, sessionId);
        ChatMessage question = findMessage(userId, requestId, ChatRole.USER);
        if (question == null || !question.getSessionId().equals(sessionId)) {
            throw new BusinessException(404, "Chat turn not found");
        }
        String normalizedAnswer = normalizeAnswer(answer);
        Map<String, Long> requestedCitations = normalizeCitations(userId, session.getBookId(), citations);

        ChatMessage existing = findMessage(userId, requestId, ChatRole.ASSISTANT);
        if (existing != null) {
            if (ChatMessageStatus.COMPLETED.name().equals(existing.getStatus())) {
                if (!normalizedAnswer.equals(existing.getContent())
                        || !requestedCitations.equals(savedCitations(userId, existing.getId()))) {
                    throw new BusinessException(409, "Chat turn was already completed");
                }
                return ChatMessageVO.from(existing);
            }
            if (!ChatMessageStatus.PENDING.name().equals(existing.getStatus())) {
                throw new BusinessException(409, "Chat turn cannot be completed");
            }
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ChatMessage message = existing == null ? new ChatMessage() : existing;
        if (existing == null) {
            message.setSessionId(sessionId);
            message.setUserId(userId);
            message.setRequestId(requestId);
            message.setRole(ChatRole.ASSISTANT.name());
            message.setCreatedAt(now);
        }
        message.setContent(normalizedAnswer);
        message.setStatus(ChatMessageStatus.COMPLETED.name());
        message.setErrorMessage(null);
        message.setUpdatedAt(now);
        if (existing == null) {
            messageMapper.insert(message);
        } else {
            updateMessage(userId, message);
            citationMapper.delete(Wrappers.<ChatMessageCitation>lambdaQuery()
                    .eq(ChatMessageCitation::getUserId, userId)
                    .eq(ChatMessageCitation::getMessageId, message.getId()));
        }
        for (Map.Entry<String, Long> citation : requestedCitations.entrySet()) {
            ChatMessageCitation row = new ChatMessageCitation();
            row.setMessageId(message.getId());
            row.setUserId(userId);
            row.setChunkId(citation.getValue());
            row.setCitationLabel(citation.getKey());
            row.setCreatedAt(now);
            citationMapper.insert(row);
        }
        touchSession(userId, sessionId, now);
        return ChatMessageVO.from(message);
    }

    @Override
    public List<ContextCitation> listAnswerCitations(Long messageId) {
        Long userId = currentUserId();
        ChatMessage message = messageMapper.selectOne(Wrappers.<ChatMessage>lambdaQuery()
                .eq(ChatMessage::getId, messageId)
                .eq(ChatMessage::getUserId, userId)
                .eq(ChatMessage::getRole, ChatRole.ASSISTANT.name()));
        if (message == null) {
            throw new BusinessException(404, "Chat message not found");
        }
        List<ChatMessageCitation> rows = citationMapper.selectList(
                Wrappers.<ChatMessageCitation>lambdaQuery()
                        .eq(ChatMessageCitation::getUserId, userId)
                        .eq(ChatMessageCitation::getMessageId, messageId)
                        .orderByAsc(ChatMessageCitation::getCitationLabel));
        if (rows.isEmpty()) {
            return List.of();
        }
        Map<Long, BookChunk> chunks = chunkMapper.selectList(Wrappers.<BookChunk>lambdaQuery()
                        .eq(BookChunk::getUserId, userId)
                        .in(BookChunk::getId, rows.stream().map(ChatMessageCitation::getChunkId).toList()))
                .stream().collect(Collectors.toMap(BookChunk::getId, Function.identity()));
        return rows.stream().map(row -> {
            BookChunk chunk = chunks.get(row.getChunkId());
            if (chunk == null) {
                throw new BusinessException(409, "Chat citation source is unavailable");
            }
            return contextCitation(row, chunk);
        }).toList();
    }

    @Override
    public List<ChatMessageVO> listMessages(Long sessionId) {
        Long userId = currentUserId();
        requireOwnedSession(userId, sessionId);
        return messageMapper.selectList(Wrappers.<ChatMessage>lambdaQuery()
                        .eq(ChatMessage::getUserId, userId)
                        .eq(ChatMessage::getSessionId, sessionId)
                        .orderByAsc(ChatMessage::getCreatedAt)
                        .orderByAsc(ChatMessage::getId))
                .stream().map(ChatMessageVO::from).toList();
    }

    @Override
    public List<ChatSessionSummaryVO> listSessions(Long bookId) {
        Long userId = currentUserId();
        requireOwnedBook(userId, bookId);
        return sessionMapper.summaries(userId, bookId).stream()
                .map(row -> new ChatSessionSummaryVO(
                        row.id(), row.preview(), row.questionCount(),
                        row.createdAt(), row.updatedAt()))
                .toList();
    }

    @Override
    public ChatConversationVO getConversation(Long bookId, Long sessionId) {
        Long userId = currentUserId();
        ChatSession session = requireOwnedSession(userId, bookId, sessionId);
        List<ChatMessage> messages = messageMapper.selectList(
                        Wrappers.<ChatMessage>lambdaQuery()
                                .eq(ChatMessage::getUserId, userId)
                                .eq(ChatMessage::getSessionId, sessionId)
                                .orderByDesc(ChatMessage::getCreatedAt)
                                .orderByDesc(ChatMessage::getId)
                                .last("LIMIT 100"))
                .reversed();
        Map<Long, List<ChatCitationVO>> citations = citationsForMessages(
                userId, messages.stream()
                        .filter(message -> ChatRole.ASSISTANT.name().equals(message.getRole()))
                        .map(ChatMessage::getId)
                        .toList());
        Map<UUID, List<AgentRunStepVO>> steps = traceQueryService == null
                ? Map.of() : traceQueryService.stepsByRequest(userId, sessionId);
        return new ChatConversationVO(
                session.getId(),
                session.getBookId(),
                session.getCreatedAt(),
                session.getUpdatedAt(),
                messages.stream()
                        .map(message -> new ChatMessageDetailVO(
                                message.getId(),
                                message.getRequestId(),
                                message.getRole(),
                                message.getContent(),
                                message.getStatus(),
                                message.getReviewSpineIndex(),
                                message.getMaxChunkIndex(),
                                message.getCreatedAt(),
                                citations.getOrDefault(message.getId(), List.of()),
                                ChatRole.ASSISTANT.name().equals(message.getRole())
                                        ? steps.getOrDefault(message.getRequestId(), List.of())
                                        : List.of(),
                                message.getAgentUsage()))
                        .toList());
    }

    @Override
    public List<ConversationMessage> recentCompletedMessages(
            Long sessionId, Long beforeMessageId, int limit) {
        Long userId = currentUserId();
        requireOwnedSession(userId, sessionId);
        int boundedLimit = Math.max(1, Math.min(limit, 10));
        return messageMapper.selectList(Wrappers.<ChatMessage>lambdaQuery()
                        .eq(ChatMessage::getUserId, userId)
                        .eq(ChatMessage::getSessionId, sessionId)
                        .in(ChatMessage::getRole, ChatRole.USER.name(), ChatRole.ASSISTANT.name())
                        .eq(ChatMessage::getStatus, ChatMessageStatus.COMPLETED.name())
                        .lt(beforeMessageId != null, ChatMessage::getId, beforeMessageId)
                        .orderByDesc(ChatMessage::getCreatedAt)
                        .orderByDesc(ChatMessage::getId)
                        .last("LIMIT " + boundedLimit))
                .reversed()
                .stream()
                .map(message -> new ConversationMessage(message.getRole(), message.getContent()))
                .toList();
    }

    private ChatSession createSession(Long userId, Long bookId) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ChatSession session = new ChatSession();
        session.setUserId(userId);
        session.setBookId(bookId);
        session.setCreatedAt(now);
        session.setUpdatedAt(now);
        sessionMapper.insert(session);
        return session;
    }

    private ChatSession requireOwnedSession(Long userId, Long sessionId) {
        if (sessionId == null || sessionId <= 0) {
            throw new BusinessException(404, "Chat session not found");
        }
        ChatSession session = sessionMapper.selectOne(Wrappers.<ChatSession>lambdaQuery()
                .eq(ChatSession::getId, sessionId)
                .eq(ChatSession::getUserId, userId));
        if (session == null) {
            throw new BusinessException(404, "Chat session not found");
        }
        return session;
    }

    private ChatSession requireOwnedSession(Long userId, Long bookId, Long sessionId) {
        ChatSession session = requireOwnedSession(userId, sessionId);
        if (!session.getBookId().equals(bookId)) {
            throw new BusinessException(404, "Chat session not found");
        }
        return session;
    }

    private void requireOwnedBook(Long userId, Long bookId) {
        long count = bookMapper.selectCount(Wrappers.<Book>lambdaQuery()
                .eq(Book::getId, bookId)
                .eq(Book::getUserId, userId));
        if (count == 0) {
            throw new BusinessException(404, BOOK_NOT_FOUND_MESSAGE);
        }
    }

    private ChatMessage findMessage(Long userId, UUID requestId, ChatRole role) {
        return messageMapper.selectOne(Wrappers.<ChatMessage>lambdaQuery()
                .eq(ChatMessage::getUserId, userId)
                .eq(ChatMessage::getRequestId, requestId)
                .eq(ChatMessage::getRole, role.name()));
    }

    private ChatTurnVO reuseOrReclaimTurn(
            Long userId,
            Long bookId,
            Long requestedSessionId,
            ChatQuestionRequest request,
            String normalizedQuestion,
            ChatMessage existingQuestion) {
        ChatSession existingSession = requireOwnedSession(userId, existingQuestion.getSessionId());
        if (!Objects.equals(existingSession.getBookId(), bookId)
                || (requestedSessionId != null && !existingSession.getId().equals(requestedSessionId))
                || !Objects.equals(request.reviewSpineIndex(), existingQuestion.getReviewSpineIndex())
                || !Objects.equals(request.maxChunkIndex(), existingQuestion.getMaxChunkIndex())
                || !normalizedQuestion.equals(existingQuestion.getContent())) {
            throw new BusinessException(409, "requestId was already used for another turn");
        }
        UUID requestId = request.requestId();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        ChatMessage existingAnswer = findMessage(userId, requestId, ChatRole.ASSISTANT);
        if (existingAnswer == null) {
            Long inserted = messageMapper.insertPendingAssistantIfAbsent(
                    existingSession.getId(), userId, requestId, now);
            if (inserted != null) {
                return new ChatTurnVO(existingSession.getId(), requestId,
                        ChatMessageVO.from(existingQuestion), null);
            }
            existingAnswer = findMessage(userId, requestId, ChatRole.ASSISTANT);
        }
        if (existingAnswer != null && ChatMessageStatus.FAILED.name().equals(existingAnswer.getStatus())) {
            int reclaimed = messageMapper.update(null, Wrappers.<ChatMessage>lambdaUpdate()
                    .eq(ChatMessage::getId, existingAnswer.getId())
                    .eq(ChatMessage::getUserId, userId)
                    .eq(ChatMessage::getStatus, ChatMessageStatus.FAILED.name())
                    .set(ChatMessage::getStatus, ChatMessageStatus.PENDING.name())
                    .set(ChatMessage::getContent, null)
                    .set(ChatMessage::getErrorMessage, null)
                    .set(ChatMessage::getUpdatedAt, now));
            if (reclaimed == 1) {
                return new ChatTurnVO(existingSession.getId(), requestId,
                        ChatMessageVO.from(existingQuestion), null);
            }
            existingAnswer = findMessage(userId, requestId, ChatRole.ASSISTANT);
        }
        return new ChatTurnVO(existingSession.getId(), requestId, ChatMessageVO.from(existingQuestion),
                existingAnswer == null ? null : ChatMessageVO.from(existingAnswer));
    }

    private Map<String, Long> normalizeCitations(
            Long userId, Long bookId, List<ContextCitation> citations) {
        Map<String, Long> normalized = new LinkedHashMap<>();
        if (citations == null) {
            return normalized;
        }
        for (ContextCitation citation : citations) {
            if (citation == null || citation.citationId() == null || citation.chunkId() == null
                    || normalized.putIfAbsent(citation.citationId(), citation.chunkId()) != null) {
                throw new BusinessException("Invalid citation");
            }
        }
        if (normalized.isEmpty()) {
            return normalized;
        }
        List<BookChunk> ownedChunks = chunkMapper.selectList(Wrappers.<BookChunk>lambdaQuery()
                .eq(BookChunk::getUserId, userId)
                .eq(BookChunk::getBookId, bookId)
                .in(BookChunk::getId, normalized.values()));
        if (ownedChunks.size() != normalized.size()) {
            throw new BusinessException(409, "Citation chunk does not belong to this book");
        }
        return normalized;
    }

    private Map<String, Long> savedCitations(Long userId, Long messageId) {
        List<ChatMessageCitation> rows = citationMapper.selectList(
                Wrappers.<ChatMessageCitation>lambdaQuery()
                        .eq(ChatMessageCitation::getUserId, userId)
                        .eq(ChatMessageCitation::getMessageId, messageId)
                        .orderByAsc(ChatMessageCitation::getCitationLabel));
        Map<String, Long> saved = new LinkedHashMap<>();
        rows.forEach(row -> saved.put(row.getCitationLabel(), row.getChunkId()));
        return saved;
    }

    private Map<Long, List<ChatCitationVO>> citationsForMessages(
            Long userId, List<Long> messageIds) {
        if (messageIds.isEmpty()) {
            return Map.of();
        }
        List<ChatMessageCitation> rows = citationMapper.selectList(
                Wrappers.<ChatMessageCitation>lambdaQuery()
                        .eq(ChatMessageCitation::getUserId, userId)
                        .in(ChatMessageCitation::getMessageId, messageIds)
                        .orderByAsc(ChatMessageCitation::getCitationLabel));
        if (rows.isEmpty()) {
            return Map.of();
        }
        Map<Long, BookChunk> chunks = chunkMapper.selectList(
                        Wrappers.<BookChunk>lambdaQuery()
                                .eq(BookChunk::getUserId, userId)
                                .in(BookChunk::getId, rows.stream()
                                        .map(ChatMessageCitation::getChunkId)
                                        .distinct()
                                        .toList()))
                .stream().collect(Collectors.toMap(BookChunk::getId, Function.identity()));
        return rows.stream()
                .filter(row -> chunks.containsKey(row.getChunkId()))
                .collect(Collectors.groupingBy(
                        ChatMessageCitation::getMessageId,
                        LinkedHashMap::new,
                        Collectors.mapping(row -> {
                            BookChunk chunk = chunks.get(row.getChunkId());
                            return ChatCitationVO.from(contextCitation(row, chunk));
                        }, Collectors.toList())));
    }

    private void touchSession(Long userId, Long sessionId, OffsetDateTime now) {
        sessionMapper.update(null, Wrappers.<ChatSession>lambdaUpdate()
                .eq(ChatSession::getId, sessionId)
                .eq(ChatSession::getUserId, userId)
                .set(ChatSession::getUpdatedAt, now));
    }

    private void updateMessage(Long userId, ChatMessage message) {
        messageMapper.update(null, Wrappers.<ChatMessage>lambdaUpdate()
                .eq(ChatMessage::getId, message.getId())
                .eq(ChatMessage::getUserId, userId)
                .set(ChatMessage::getContent, message.getContent())
                .set(ChatMessage::getStatus, message.getStatus())
                .set(ChatMessage::getErrorMessage, message.getErrorMessage())
                .set(ChatMessage::getUpdatedAt, message.getUpdatedAt()));
    }

    private String normalizeQuestion(String question) {
        if (question == null || question.isBlank()) {
            throw new BusinessException("Question must not be blank");
        }
        String normalized = question.trim();
        if (normalized.length() > MAX_QUESTION_LENGTH) {
            throw new BusinessException("Question must not exceed 4000 characters");
        }
        return normalized;
    }

    private String normalizeAnswer(String answer) {
        if (answer == null || answer.isBlank()) {
            throw new BusinessException("Answer must not be blank");
        }
        String normalized = answer.trim();
        if (normalized.length() > MAX_ANSWER_LENGTH) {
            throw new BusinessException("Answer is too long");
        }
        return normalized;
    }

    private ContextCitation contextCitation(ChatMessageCitation row, BookChunk chunk) {
        SourceAnchor source = anchor(chunk);
        String text = chunk.getContent();
        if (row.getAgentExcerpt() != null) {
            text = row.getAgentExcerpt();
            source = new SourceAnchor(source.chapterTitle(), source.spineIndex(), source.chunkIndex(), text);
        }
        return new ContextCitation(row.getCitationLabel(), chunk.getId(), chunk.getBookId(), text, source);
    }

    private SourceAnchor anchor(BookChunk chunk) {
        try {
            return objectMapper.readValue(chunk.getAnchorJson(), SourceAnchor.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read chat citation anchor", exception);
        }
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
