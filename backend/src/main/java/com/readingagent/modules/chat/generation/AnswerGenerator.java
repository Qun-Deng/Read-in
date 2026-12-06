package com.readingagent.modules.chat.generation;

import com.readingagent.modules.rag.context.ContextPacket;

public interface AnswerGenerator {

    String generate(ContextPacket packet);
}
