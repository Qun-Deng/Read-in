package com.readingagent.modules.echo.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.echo.CrossBookEchoSkill;
import com.readingagent.modules.echo.judge.EchoRelationJudge;
import com.readingagent.modules.echo.mapper.CrossBookEchoMapper;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoCandidateType;
import com.readingagent.modules.echo.model.EchoEvidenceBundle;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.model.EchoRelationType;
import com.readingagent.modules.echo.model.EchoStatus;
import com.readingagent.modules.echo.model.entity.CrossBookEcho;
import com.readingagent.modules.echo.model.vo.CrossBookEchoVO;
import com.readingagent.modules.echo.model.vo.EchoEvidenceVO;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.echo.service.EchoSuggestionWriter;
import com.readingagent.modules.graph.link.KnowledgeLinkWriter;
import com.readingagent.modules.note.mapper.NoteMapper;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CrossBookEchoServiceImpl implements CrossBookEchoService {
    private static final int MAX_SUGGESTIONS = 3;
    private static final int MAX_JUDGEMENTS = 5;
    private static final int IGNORE_COOLDOWN_DAYS = 30;

    private final CrossBookEchoSkill echoSkill;
    private final EchoRelationJudge relationJudge;
    private final EchoSuggestionWriter suggestionWriter;
    private final CrossBookEchoMapper echoMapper;
    private final NoteMapper noteMapper;
    private final BookChunkMapper chunkMapper;
    private final ObjectMapper objectMapper;
    private final KnowledgeLinkWriter linkWriter;

    public CrossBookEchoServiceImpl(
            CrossBookEchoSkill echoSkill,
            EchoRelationJudge relationJudge,
            EchoSuggestionWriter suggestionWriter,
            CrossBookEchoMapper echoMapper,
            NoteMapper noteMapper,
            BookChunkMapper chunkMapper,
            ObjectMapper objectMapper,
            KnowledgeLinkWriter linkWriter) {
        this.echoSkill = echoSkill;
        this.relationJudge = relationJudge;
        this.suggestionWriter = suggestionWriter;
        this.echoMapper = echoMapper;
        this.noteMapper = noteMapper;
        this.chunkMapper = chunkMapper;
        this.objectMapper = objectMapper;
        this.linkWriter = linkWriter;
    }

    @Override
    public List<CrossBookEchoVO> evaluateForNote(Long sourceNoteId) {
        Long userId = currentUserId();
        EchoEvidenceBundle evidence = echoSkill.collect(sourceNoteId);
        List<EchoCandidate> candidates = candidates(evidence);
        if (candidates.isEmpty()) {
            return List.of();
        }
        Map<String, EchoCandidate> byKey = new LinkedHashMap<>();
        candidates.forEach(candidate -> byKey.put(candidate.key(), candidate));
        List<EchoJudgement> judgements = relationJudge.judge(
                evidence.source(), candidates, MAX_JUDGEMENTS).stream()
                .filter(judgement -> judgement != null
                        && judgement.relationType() != null
                        && byKey.containsKey(judgement.candidateKey()))
                .limit(MAX_JUDGEMENTS)
                .toList();
        linkWriter.write(userId, evidence.source(), judgements, byKey);
        // 跨书回声 keeps showing cross-book suggestions only, until the graph replaces it.
        Long sourceBookId = evidence.source().bookId();
        List<EchoJudgement> crossBook = judgements.stream()
                .filter(judgement -> !sourceBookId.equals(byKey.get(judgement.candidateKey()).bookId()))
                .limit(MAX_SUGGESTIONS)
                .toList();
        return suggestionWriter.write(userId, evidence.source(), crossBook, byKey).stream()
                .map(this::toVO)
                .toList();
    }

    @Override
    public List<CrossBookEchoVO> list(Long bookId, EchoStatus status) {
        Long userId = currentUserId();
        var query = Wrappers.<CrossBookEcho>lambdaQuery()
                .eq(CrossBookEcho::getUserId, userId)
                .eq(CrossBookEcho::getStatus,
                        (status == null ? EchoStatus.PENDING : status).name())
                .orderByDesc(CrossBookEcho::getCreatedAt)
                .orderByDesc(CrossBookEcho::getId);
        if (bookId != null) {
            query.eq(CrossBookEcho::getSourceBookId, bookId);
        }
        return echoMapper.selectList(query).stream().map(this::toVO).toList();
    }

    @Override
    public CrossBookEchoVO get(Long echoId) {
        return toVO(requireOwned(currentUserId(), echoId));
    }

    @Override
    @Transactional
    public CrossBookEchoVO save(Long echoId) {
        Long userId = currentUserId();
        CrossBookEcho echo = requireOwned(userId, echoId);
        if (EchoStatus.IGNORED.name().equals(echo.getStatus())) {
            throw new BusinessException(409, "Ignored Echo cannot be saved");
        }
        if (!EchoStatus.SAVED.name().equals(echo.getStatus())) {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            int updated = echoMapper.markSavedIfPending(echoId, userId, now);
            if (updated == 0) {
                CrossBookEcho current = requireOwned(userId, echoId);
                if (EchoStatus.SAVED.name().equals(current.getStatus())) {
                    return toVO(current);
                }
                throw new BusinessException(409, "Echo changed while it was being saved");
            }
            echo.setStatus(EchoStatus.SAVED.name());
            echo.setSavedAt(now);
            echo.setUpdatedAt(now);
        }
        return toVO(echo);
    }

    @Override
    @Transactional
    public CrossBookEchoVO ignore(Long echoId) {
        Long userId = currentUserId();
        CrossBookEcho echo = requireOwned(userId, echoId);
        if (EchoStatus.SAVED.name().equals(echo.getStatus())) {
            throw new BusinessException(409, "Saved Echo cannot be ignored");
        }
        if (EchoStatus.IGNORED.name().equals(echo.getStatus())) {
            return toVO(echo);
        }
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        OffsetDateTime until = now.plusDays(IGNORE_COOLDOWN_DAYS);
        int updated = echoMapper.markIgnoredIfPending(echoId, userId, now, until);
        if (updated == 0) {
            CrossBookEcho current = requireOwned(userId, echoId);
            if (EchoStatus.IGNORED.name().equals(current.getStatus())) {
                return toVO(current);
            }
            throw new BusinessException(409, "Echo changed while it was being ignored");
        }
        echo.setStatus(EchoStatus.IGNORED.name());
        echo.setIgnoredAt(now);
        echo.setIgnoredUntil(until);
        echo.setUpdatedAt(now);
        return toVO(echo);
    }

    private List<EchoCandidate> candidates(EchoEvidenceBundle bundle) {
        List<EchoCandidate> candidates = new ArrayList<>();
        bundle.relatedNotes().forEach(note -> candidates.add(new EchoCandidate(
                "NOTE:" + note.noteId(),
                EchoCandidateType.NOTE,
                note.noteId(),
                note.bookId(),
                note.bookTitle(),
                note.cfiRange(),
                note.chapterTitle(),
                null,
                note.quoteText(),
                note.noteContent())));
        bundle.relatedChunks().forEach(chunk -> candidates.add(new EchoCandidate(
                "CHUNK:" + chunk.chunkId(),
                EchoCandidateType.CHUNK,
                chunk.chunkId(),
                chunk.bookId(),
                chunk.bookTitle(),
                null,
                chunk.anchor().chapterTitle(),
                chunk.anchor().spineIndex(),
                chunk.anchor().excerpt(),
                chunk.content())));
        return candidates;
    }

    private CrossBookEchoVO toVO(CrossBookEcho echo) {
        Long userId = echo.getUserId();
        var source = noteMapper.findWithBook(userId, echo.getSourceNoteId());
        if (source == null) {
            throw new BusinessException(409, "Echo source note is unavailable");
        }
        EchoEvidenceVO sourceEvidence = new EchoEvidenceVO(
                source.id(),
                null,
                source.bookId(),
                source.bookTitle(),
                source.cfiRange(),
                source.chapterTitle(),
                null,
                source.quoteText(),
                source.noteContent());
        EchoEvidenceVO candidateEvidence;
        if (EchoCandidateType.NOTE.name().equals(echo.getCandidateType())) {
            var candidate = noteMapper.findWithBook(userId, echo.getCandidateNoteId());
            if (candidate == null) {
                throw new BusinessException(409, "Echo candidate note is unavailable");
            }
            candidateEvidence = new EchoEvidenceVO(
                    candidate.id(), null, candidate.bookId(), candidate.bookTitle(),
                    candidate.cfiRange(), candidate.chapterTitle(), null,
                    candidate.quoteText(), candidate.noteContent());
        } else {
            var candidate = chunkMapper.findWithBook(userId, echo.getCandidateChunkId());
            if (candidate == null) {
                throw new BusinessException(409, "Echo candidate chunk is unavailable");
            }
            SourceAnchor anchor = anchor(candidate.anchorJson());
            candidateEvidence = new EchoEvidenceVO(
                    null, candidate.chunkId(), candidate.bookId(), candidate.bookTitle(),
                    null, anchor.chapterTitle(), anchor.spineIndex(), anchor.excerpt(), candidate.content());
        }
        return new CrossBookEchoVO(
                echo.getId(),
                EchoStatus.valueOf(echo.getStatus()),
                EchoCandidateType.valueOf(echo.getCandidateType()),
                EchoRelationType.valueOf(echo.getRelationType()),
                echo.getExplanation(),
                sourceEvidence,
                candidateEvidence,
                echo.getCreatedAt(),
                echo.getSavedAt(),
                echo.getIgnoredUntil());
    }

    private CrossBookEcho requireOwned(Long userId, Long echoId) {
        CrossBookEcho echo = echoMapper.selectOne(Wrappers.<CrossBookEcho>lambdaQuery()
                .eq(CrossBookEcho::getId, echoId)
                .eq(CrossBookEcho::getUserId, userId));
        if (echo == null) {
            throw new BusinessException(404, "Echo not found");
        }
        return echo;
    }

    private SourceAnchor anchor(String json) {
        try {
            return objectMapper.readValue(json, SourceAnchor.class);
        } catch (JsonProcessingException exception) {
            throw new IllegalStateException("Unable to read Echo candidate anchor", exception);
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
