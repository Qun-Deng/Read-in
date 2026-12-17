package com.readingagent.modules.event.outbox;

import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
public class DomainOutboxEvent {
    private Long id;
    private String eventKey;
    private String eventType;
    private String payload;
    private int attempts;
    private String claimId;
}
