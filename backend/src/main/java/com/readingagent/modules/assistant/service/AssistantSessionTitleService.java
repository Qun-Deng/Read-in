package com.readingagent.modules.assistant.service;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.assistant.agent.AssistantSessionTitleGenerator;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/** Asynchronously generates and saves a concise title for untitled 伴读助手 sessions. */
@Service
public class AssistantSessionTitleService {
    private static final Logger log = LoggerFactory.getLogger(AssistantSessionTitleService.class);

    private final AssistantConversationStore store;
    private final AssistantSessionTitleGenerator generator;
    private final Executor executor;
    private final boolean enabled;

    @Autowired
    public AssistantSessionTitleService(
            AssistantConversationStore store,
            AssistantSessionTitleGenerator generator,
            @Qualifier("chatStreamExecutor") Executor executor,
            @Value("${assistant.title.enabled:true}") boolean enabled) {
        this.store = store;
        this.generator = generator;
        this.executor = executor;
        this.enabled = enabled;
    }

    public void scheduleAutoTitle(long userId, long sessionId, String question, String answer) {
        if (!enabled) {
            return;
        }
        AiCallContext.Snapshot asyncContext = AiCallContext.current()
                .withTaskAndPhase(AiCallContext.current().taskKind(), AiPhase.TITLE);
        Runnable work = () -> UserContext.runAs(userId, () -> AiCallContext.runWith(asyncContext, () -> {
            try {
                generateAndSaveIfAbsent(userId, sessionId, question, answer);
            } catch (RuntimeException exception) {
                log.warn("Async auto-title failed for session {}: {}", sessionId, exception.getClass().getSimpleName());
            }
        }));
        try {
            executor.execute(work);
        } catch (RejectedExecutionException busy) {
            // Optional work must not skip memory consolidation when the stream queue is full.
            log.warn("Auto-title skipped for session {}: queue full", sessionId);
        }
    }

    public Optional<String> generateAndSaveIfAbsent(long userId, long sessionId, String question, String answer) {
        if (store.hasTitle(userId, sessionId)) {
            return Optional.empty();
        }
        Optional<String> generated = generator.generateTitle(question, answer)
                .map(String::strip)
                .filter(title -> !title.isEmpty());
        if (generated.isEmpty()) {
            return Optional.empty();
        }
        String title = generated.get();
        if (title.length() > 100) {
            title = title.substring(0, 100).strip();
        }
        boolean saved = store.setTitleIfAbsent(userId, sessionId, title);
        return saved ? Optional.of(title) : Optional.empty();
    }
}
