package com.readingagent.modules.readingagent.engine;

import com.readingagent.common.exception.BusinessException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import reactor.core.publisher.Flux;
import static org.assertj.core.api.Assertions.*;

class AnswerGenerationTest {
    private ChatResponse chunk(String text, String reason) {
        var metadata = ChatGenerationMetadata.builder().finishReason(reason).build();
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text), metadata)));
    }

    @Test
    void distinguishesAnEmptyLengthStopFromPartialTextAndASuccessfulStop() {
        var empty = AnswerGeneration.visible(Flux.just(chunk(" ", "length")));
        assertThat(empty.collectList().block()).isEmpty();
        var parts = new java.util.ArrayList<String>();
        var partial = AnswerGeneration.visible(Flux.just(chunk("前半句", ""), chunk("和", "LENGTH")));
        assertThatThrownBy(() -> partial.doOnNext(parts::add).blockLast())
                .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.getCode()).isEqualTo(422));
        assertThat(parts).containsExactly("前半句", "和");
        assertThat(AnswerGeneration.visible(Flux.just(chunk("答案", "stop"))).blockLast()).isEqualTo("答案");
    }
}
