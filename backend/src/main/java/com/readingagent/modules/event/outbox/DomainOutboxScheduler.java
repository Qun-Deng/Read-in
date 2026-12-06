package com.readingagent.modules.event.outbox;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "echo.outbox.enabled", havingValue = "true", matchIfMissing = true)
public class DomainOutboxScheduler {
    private final DomainOutboxPublisher outboxPublisher;

    public DomainOutboxScheduler(DomainOutboxPublisher outboxPublisher) {
        this.outboxPublisher = outboxPublisher;
    }

    @Scheduled(fixedDelayString = "${echo.outbox.poll-interval-ms:2000}")
    public void publishPending() {
        outboxPublisher.publishPending();
    }
}
