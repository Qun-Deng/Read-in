package com.readingagent.common.storage;

import java.io.IOException;
import java.io.InputStream;
import java.util.Objects;

public record StoredObject(InputStream stream, long contentLength, String contentType)
        implements AutoCloseable {

    public StoredObject {
        Objects.requireNonNull(stream, "stream");
        Objects.requireNonNull(contentType, "contentType");
    }

    @Override
    public void close() throws IOException {
        stream.close();
    }
}
