package com.readingagent.modules.echo.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.modules.echo.mapper.CrossBookEchoMapper;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoCandidateType;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.model.EchoStatus;
import com.readingagent.modules.echo.model.entity.CrossBookEcho;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class EchoSuggestionWriter {
    private final CrossBookEchoMapper echoMapper;

    public EchoSuggestionWriter(CrossBookEchoMapper echoMapper) {
        this.echoMapper = echoMapper;
    }

    @Transactional
    public List<CrossBookEcho> write(
            Long userId,
            SourceNoteEvidence source,
            List<EchoJudgement> judgements,
            Map<String, EchoCandidate> candidates) {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<CrossBookEcho> written = new ArrayList<>();
        for (EchoJudgement judgement : judgements) {
            EchoCandidate candidate = candidates.get(judgement.candidateKey());
            if (candidate == null || judgement.relationType() == null
                    || judgement.explanation() == null || judgement.explanation().isBlank()) {
                continue;
            }
            String dedupKey = dedupKey(source.noteId(), candidate);
            CrossBookEcho existing = echoMapper.selectOne(Wrappers.<CrossBookEcho>lambdaQuery()
                    .eq(CrossBookEcho::getUserId, userId)
                    .eq(CrossBookEcho::getDedupKey, dedupKey));
            if (existing != null) {
                if (EchoStatus.IGNORED.name().equals(existing.getStatus())
                        && existing.getIgnoredUntil() != null
                        && existing.getIgnoredUntil().isAfter(now)) {
                    continue;
                }
                if (!EchoStatus.IGNORED.name().equals(existing.getStatus())) {
                    continue;
                }
                existing.setRelationType(judgement.relationType().name());
                existing.setExplanation(judgement.explanation().trim());
                existing.setStatus(EchoStatus.PENDING.name());
                existing.setIgnoredUntil(null);
                existing.setIgnoredAt(null);
                existing.setUpdatedAt(now);
                update(userId, existing);
                written.add(existing);
                continue;
            }

            CrossBookEcho echo = new CrossBookEcho();
            echo.setUserId(userId);
            echo.setSourceNoteId(source.noteId());
            echo.setSourceBookId(source.bookId());
            echo.setCandidateType(candidate.type().name());
            echo.setCandidateNoteId(candidate.type() == EchoCandidateType.NOTE ? candidate.id() : null);
            echo.setCandidateChunkId(candidate.type() == EchoCandidateType.CHUNK ? candidate.id() : null);
            echo.setRelationType(judgement.relationType().name());
            echo.setExplanation(judgement.explanation().trim());
            echo.setStatus(EchoStatus.PENDING.name());
            echo.setDedupKey(dedupKey);
            echo.setCreatedAt(now);
            echo.setUpdatedAt(now);
            echoMapper.insert(echo);
            written.add(echo);
        }
        return written;
    }

    private void update(Long userId, CrossBookEcho echo) {
        echoMapper.update(null, Wrappers.<CrossBookEcho>lambdaUpdate()
                .eq(CrossBookEcho::getId, echo.getId())
                .eq(CrossBookEcho::getUserId, userId)
                .set(CrossBookEcho::getRelationType, echo.getRelationType())
                .set(CrossBookEcho::getExplanation, echo.getExplanation())
                .set(CrossBookEcho::getStatus, echo.getStatus())
                .set(CrossBookEcho::getIgnoredUntil, null)
                .set(CrossBookEcho::getIgnoredAt, null)
                .set(CrossBookEcho::getUpdatedAt, echo.getUpdatedAt()));
    }

    private String dedupKey(Long sourceNoteId, EchoCandidate candidate) {
        String value = sourceNoteId + "|" + candidate.type().name() + "|" + candidate.id();
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to create Echo dedup key", exception);
        }
    }
}
