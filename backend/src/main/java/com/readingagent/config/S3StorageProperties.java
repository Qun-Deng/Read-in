package com.readingagent.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "storage.s3")
public record S3StorageProperties(
        URI endpoint,
        String accessKey,
        String secretKey,
        String bucket,
        String region,
        boolean pathStyleAccess,
        Duration presignedUrlTtl) {
}
