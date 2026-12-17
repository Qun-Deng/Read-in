package com.readingagent.modules.readingagent.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.readingagent.context.EvidenceRegistry;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.util.Map;
import org.springframework.ai.chat.model.ToolContext;

/**
 * Immutable server-side {@link ToolContext} keys and enforcement helpers.
 * All security-sensitive constraints (userId, locked bookId, spoilerGuard, maxChunkIndex) are read
 * exclusively from {@link ToolContext}, never from LLM-supplied arguments.
 */
public final class AgentToolContextKeys {
    public static final String RESOLVED_SCOPE = "readin.resolvedScope";
    public static final String EVIDENCE_REGISTRY = "readin.evidenceRegistry";
    public static final String PUBLIC_QUERY_INPUT = "readin.publicQueryInput";

    public static Map<String,Object> forTurn(ResolvedScope scope,EvidenceRegistry registry,String question) {
        if (!scope.allowExternalKnowledge()) return asMap(scope,registry);
        return Map.of(RESOLVED_SCOPE,scope,EVIDENCE_REGISTRY,registry,PUBLIC_QUERY_INPUT,question);
    }

    private AgentToolContextKeys() {
    }

    public static Map<String, Object> asMap(ResolvedScope scope, EvidenceRegistry registry) {
        return Map.of(RESOLVED_SCOPE, scope, EVIDENCE_REGISTRY, registry);
    }

    public static ToolContext create(ResolvedScope scope, EvidenceRegistry registry) {
        return new ToolContext(asMap(scope, registry));
    }

    public static ResolvedScope requireScope(ToolContext context) {
        if (context == null || !(context.getContext().get(RESOLVED_SCOPE) instanceof ResolvedScope scope)) {
            throw new BusinessException(500, "Missing resolved reading scope in tool context");
        }
        return scope;
    }

    public static EvidenceRegistry requireRegistry(ToolContext context) {
        if (context == null || !(context.getContext().get(EVIDENCE_REGISTRY) instanceof EvidenceRegistry registry)) {
            throw new BusinessException(500, "Missing evidence registry in tool context");
        }
        return registry;
    }

    /**
     * Locks book-scoped tools to {@code scope.bookId()} so prompt injection cannot pivot to another book.
     */
    public static Long enforceBookId(ResolvedScope scope, Long requestedBookId) {
        if (scope.isBookLocked()) {
            return scope.bookId();
        }
        return requestedBookId;
    }
}
