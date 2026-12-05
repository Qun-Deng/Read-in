package com.readingagent.config;

import java.net.URI;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

@Configuration
@EnableConfigurationProperties(S3StorageProperties.class)
public class S3StorageConfig {

    @Bean
    public S3Client s3Client(S3StorageProperties properties) {
        validate(properties);
        return S3Client.builder()
                .endpointOverride(properties.endpoint())
                .credentialsProvider(credentials(properties))
                .region(Region.of(properties.region()))
                .serviceConfiguration(serviceConfiguration(properties))
                .httpClientBuilder(UrlConnectionHttpClient.builder())
                .build();
    }

    @Bean
    public S3Presigner s3Presigner(S3StorageProperties properties) {
        validate(properties);
        return S3Presigner.builder()
                .endpointOverride(properties.endpoint())
                .credentialsProvider(credentials(properties))
                .region(Region.of(properties.region()))
                .serviceConfiguration(serviceConfiguration(properties))
                .build();
    }

    private S3Configuration serviceConfiguration(S3StorageProperties properties) {
        return S3Configuration.builder()
                .pathStyleAccessEnabled(properties.pathStyleAccess())
                .chunkedEncodingEnabled(false)
                .build();
    }

    private StaticCredentialsProvider credentials(S3StorageProperties properties) {
        return StaticCredentialsProvider.create(
                AwsBasicCredentials.create(properties.accessKey(), properties.secretKey()));
    }

    private void validate(S3StorageProperties properties) {
        URI endpoint = properties.endpoint();
        if (endpoint == null || !("http".equalsIgnoreCase(endpoint.getScheme())
                || "https".equalsIgnoreCase(endpoint.getScheme()))) {
            throw new IllegalStateException("storage.s3.endpoint must be an HTTP(S) URI");
        }
        requireText(properties.accessKey(), "storage.s3.access-key");
        requireText(properties.secretKey(), "storage.s3.secret-key");
        requireText(properties.region(), "storage.s3.region");
        String bucket = properties.bucket();
        if (bucket == null || !bucket.matches("[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]")
                || bucket.contains("..")) {
            throw new IllegalStateException("storage.s3.bucket is not a valid bucket name");
        }
        Duration ttl = properties.presignedUrlTtl();
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalStateException("storage.s3.presigned-url-ttl must be positive");
        }
    }

    private void requireText(String value, String property) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(property + " must not be blank");
        }
    }
}
