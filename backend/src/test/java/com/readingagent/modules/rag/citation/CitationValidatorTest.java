package com.readingagent.modules.rag.citation;

import com.readingagent.modules.pipeline.parser.SourceAnchor;
import com.readingagent.modules.rag.context.ContextCitation;
import com.readingagent.modules.rag.context.ContextPacket;
import com.readingagent.modules.rag.context.ContextSnapshot;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class CitationValidatorTest {
    private final CitationValidator validator = new CitationValidator();

    @Test
    void keepsCitationsThatBelongToTheCurrentContext() {
        ContextPacket packet = packet(citation("C1", 101L), citation("C2", 102L));

        ValidatedAnswer answer = validator.validate(packet,
                "Supported [C1], repeated [C1], forged [C9], and ignored [C2].");

        assertThat(answer.text()).isEqualTo("Supported [C1], repeated [C1], forged , and ignored [C2].");
        assertThat(answer.citations()).extracting(ContextCitation::chunkId).containsExactly(101L, 102L);
    }

    @Test
    void removesEveryCitationWhenTheContextHasNoReferences() {
        ValidatedAnswer answer = validator.validate(packet(), "Unsupported [C1] and [chunk:123].");

        assertThat(answer.text()).isEqualTo("Unsupported  and [chunk:123].");
        assertThat(answer.citations()).isEmpty();
    }

    @Test
    void handlesNullModelTextWithoutInventingCitations() {
        ValidatedAnswer answer = validator.validate(packet(citation("C1", 101L)), null);

        assertThat(answer.text()).isEmpty();
        assertThat(answer.citations()).isEmpty();
    }

    private ContextPacket packet(ContextCitation... citations) {
        return new ContextPacket("system", "user", List.of(citations),
                new ContextSnapshot("book_qa", 1, 10L, null, 10,
                        List.of(), List.of(), null));
    }

    private ContextCitation citation(String id, Long chunkId) {
        return new ContextCitation(id, chunkId, 10L, "content",
                new SourceAnchor("Chapter", 1, 0, "excerpt"));
    }
}
