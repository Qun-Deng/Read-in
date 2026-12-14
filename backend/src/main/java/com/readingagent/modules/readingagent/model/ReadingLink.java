package com.readingagent.modules.readingagent.model;

import com.readingagent.common.exception.BusinessException;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;

/** An explicitly authorized branch of a book conversation, never an expansion of the book scope. */
public record ReadingLink(@NotNull Step step, @NotNull UUID originRequestId, @Positive long sourceBookId,
                          @Positive Long targetBookId, boolean allowShelf, boolean useHighlights) {
    public enum Step { DISCOVER, COMPARE, DRAFT }

    public void validate(ReadingAgentRequest request, ResolvedScope scope) {
        boolean first = step == Step.DISCOVER;
        if (!allowShelf || scope.level() != ScopeLevel.LIBRARY || scope.bookId() != null || scope.spoilerGuard()
                || request.scope() == null || request.scope().level() != ScopeLevel.LIBRARY
                || Boolean.TRUE.equals(request.scope().spoilerGuard())
                || request.intentHint() != null || scope.selection() != null || scope.graphAnchor() != null
                || scope.allowExternalKnowledge() || first != (request.sessionId() == null)
                || first != (request.replyTo() == null) || first != (targetBookId == null)
                || first && useHighlights || Long.valueOf(sourceBookId).equals(targetBookId)) {
            throw new BusinessException(400, "跨书联想需要单独授权，且不能与其他阅读范围混用。");
        }
    }

    public boolean follows(ReadingLink prior) {
        if (prior == null || !originRequestId.equals(prior.originRequestId) || sourceBookId != prior.sourceBookId)
            return false;
        if (prior.step == Step.DISCOVER) return step == Step.COMPARE;
        if (prior.step != Step.COMPARE || !prior.targetBookId.equals(targetBookId)) return false;
        return step == Step.COMPARE || (step == Step.DRAFT && useHighlights == prior.useHighlights);
    }
}
