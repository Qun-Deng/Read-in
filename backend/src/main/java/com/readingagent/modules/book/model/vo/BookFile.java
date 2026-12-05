package com.readingagent.modules.book.model.vo;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

public record BookFile(InputStream content, long contentLength, String contentType)
        implements AutoCloseable {

    public BookFile {
        Objects.requireNonNull(content, "content");
        Objects.requireNonNull(contentType, "contentType");
    }

    @Override
    public void close() throws IOException {
        content.close();
    }
}
