package com.readingagent.modules.book.model.vo;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

public record BookFile(
        InputStream content,
        long contentLength,
        String contentType,
        String etag,
        boolean notModified)
        implements AutoCloseable {

    public BookFile {
        if (!notModified) {
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(contentType, "contentType");
        }
        Objects.requireNonNull(etag, "etag");
    }

    public static BookFile of(InputStream content, long contentLength, String contentType, String etag) {
        return new BookFile(content, contentLength, contentType, etag, false);
    }

    public static BookFile notModified(String etag) {
        return new BookFile(null, 0L, null, etag, true);
    }

    @Override
    public void close() throws IOException {
        if (content != null) {
            content.close();
        }
    }
}
