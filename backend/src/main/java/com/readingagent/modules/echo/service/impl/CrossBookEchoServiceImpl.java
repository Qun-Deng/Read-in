package com.readingagent.modules.echo.service.impl;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.echo.CrossBookEchoSkill;
import com.readingagent.modules.echo.judge.EchoRelationJudge;
import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoCandidateType;
import com.readingagent.modules.echo.model.EchoEvidenceBundle;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.service.CrossBookEchoService;
import com.readingagent.modules.graph.GraphWork;
import com.readingagent.modules.graph.link.KnowledgeLinkWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

@Service
public class CrossBookEchoServiceImpl implements CrossBookEchoService {
    private static final int MAX_JUDGEMENTS = 5;

    private final CrossBookEchoSkill echoSkill;
    private final EchoRelationJudge relationJudge;
    private final KnowledgeLinkWriter linkWriter;
    private final GraphWork work;

    public CrossBookEchoServiceImpl(
            CrossBookEchoSkill echoSkill,
            EchoRelationJudge relationJudge,
            KnowledgeLinkWriter linkWriter,
            GraphWork work) {
        this.echoSkill = echoSkill;
        this.relationJudge = relationJudge;
        this.linkWriter = linkWriter;
        this.work = work;
    }

    @Override
    public int evaluateForNote(Long sourceNoteId) {
        return work.commit(prepare(sourceNoteId));
    }

    @Override
    public GraphWork.Prepared<Integer> prepare(Long sourceNoteId) {
        GraphWork.requireOutsideTransaction();
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        EchoEvidenceBundle evidence = echoSkill.collect(sourceNoteId);
        TaskCancellation.check();
        if (!sourceNoteId.equals(evidence.source().noteId())) {
            throw new IllegalStateException("Echo source mismatch");
        }
        List<EchoCandidate> candidates = candidates(evidence);
        if (candidates.isEmpty()) {
            return () -> 0;
        }
        Map<String, EchoCandidate> byKey = new LinkedHashMap<>();
        candidates.forEach(candidate -> byKey.put(candidate.key(), candidate));
        List<EchoJudgement> judgements = relationJudge.judge(evidence.source(), candidates, MAX_JUDGEMENTS).stream()
                .filter(judgement -> judgement != null
                        && judgement.relationType() != null
                        && byKey.containsKey(judgement.candidateKey()))
                .limit(MAX_JUDGEMENTS)
                .toList();
        return () -> linkWriter.write(userId, evidence.source(), judgements, byKey);
    }

    private List<EchoCandidate> candidates(EchoEvidenceBundle bundle) {
        List<EchoCandidate> candidates = new ArrayList<>();
        bundle.relatedNotes().forEach(note -> candidates.add(new EchoCandidate(
                "NOTE:" + note.noteId(), EchoCandidateType.NOTE, note.noteId(), note.bookId(), note.bookTitle(),
                note.cfiRange(), note.chapterTitle(), null, note.quoteText(), note.noteContent())));
        bundle.relatedChunks().forEach(chunk -> candidates.add(new EchoCandidate(
                "CHUNK:" + chunk.chunkId(), EchoCandidateType.CHUNK, chunk.chunkId(), chunk.bookId(), chunk.bookTitle(),
                null, chunk.anchor().chapterTitle(), chunk.anchor().spineIndex(), chunk.anchor().excerpt(),
                chunk.content())));
        return candidates;
    }
}
