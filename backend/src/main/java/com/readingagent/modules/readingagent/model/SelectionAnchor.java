package com.readingagent.modules.readingagent.model;

import jakarta.validation.constraints.Size;

/**
 * Highlighted passage and surrounding context when the reader invokes the agent from a selection.
 */
public record SelectionAnchor(
        @Size(max = 2000) String quote,
        @Size(max = 500) String cfi,
        @Size(max = 600) String beforeContext,
        @Size(max = 600) String afterContext) {
}
