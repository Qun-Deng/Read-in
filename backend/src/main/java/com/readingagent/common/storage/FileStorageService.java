package com.readingagent.common.storage;

import java.io.InputStream;
import java.net.URI;
import java.time.Duration;

public interface FileStorageService {

    void upload(String objectKey, InputStream content, long contentLength, String contentType);

    StoredObject download(String objectKey);

    void delete(String objectKey);

    URI createPresignedDownloadUrl(String objectKey);

    URI createPresignedDownloadUrl(String objectKey, Duration ttl);
}
