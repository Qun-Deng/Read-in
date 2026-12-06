package com.readingagent.modules.chat.generation;

import com.readingagent.modules.rag.context.ContextPacket;
import reactor.core.publisher.Flux;

public interface StreamingAnswerGenerator {

    Flux<String> stream(ContextPacket packet);
}
