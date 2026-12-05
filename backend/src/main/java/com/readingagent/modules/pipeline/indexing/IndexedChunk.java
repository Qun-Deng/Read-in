package com.readingagent.modules.pipeline.indexing;

import com.readingagent.modules.pipeline.parser.ParsedChunk;

public record IndexedChunk(ParsedChunk chunk, float[] embedding) {
}
