package com.readingagent.modules.assistant.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.EvidenceItem.EvidenceType;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchInput;
import com.readingagent.modules.echo.tool.CrossBookChunkSearchTool;
import java.util.List;
import org.springframework.stereotype.Component;

/** Passages from every indexed book, by vector similarity. Without an embedding model it finds nothing. */
@Component
public class LibraryPassageSearchTool implements ReadOnlyAgentTool<LibraryPassageSearchTool.Input, ToolResult> {

    public record Input(String query, int limit) {
    }

    private final CrossBookChunkSearchTool chunkSearch;

    public LibraryPassageSearchTool(CrossBookChunkSearchTool chunkSearch) {
        this.chunkSearch = chunkSearch;
    }

    @Override
    public ToolResult execute(Input input) {
        try {
            var chunks = chunkSearch.execute(new CrossBookChunkSearchInput(
                    input.query(), null, Math.max(1, Math.min(input.limit(), 8))));
            return new ToolResult(chunks.stream().map(chunk -> new EvidenceItem(null, EvidenceType.PASSAGE,
                    null, null, chunk.chunkId(), chunk.bookId(), chunk.bookTitle(), chunk.anchor().chapterTitle(),
                    chunk.content(), null, chunk.anchor().spineIndex())).toList(), List.of());
        } catch (BusinessException exception) {
            if (exception.getCode() == 503) {
                return ToolResult.empty();
            }
            throw exception;
        }
    }
}
