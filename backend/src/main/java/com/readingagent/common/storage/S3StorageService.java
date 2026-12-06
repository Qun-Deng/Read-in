package com.readingagent.common.storage;

import com.readingagent.config.S3StorageProperties;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Objects;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CreateBucketRequest;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadBucketRequest;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;
import software.amazon.awssdk.services.s3.presigner.model.GetObjectPresignRequest;

@Service
public class S3StorageService implements FileStorageService {
    private static final int MAX_OBJECT_KEY_BYTES = 1024;
    private static final Duration MAX_PRESIGNED_TTL = Duration.ofDays(7);

    private final S3Client s3Client;
    private final S3Presigner presigner;
    private final String bucket;
    private final Duration defaultPresignedTtl;
    private final Object bucketLock = new Object();
    private volatile boolean bucketReady;

    public S3StorageService(S3Client s3Client, S3Presigner presigner, S3StorageProperties properties) {
        this.s3Client = s3Client;
        this.presigner = presigner;
        this.bucket = properties.bucket();
        this.defaultPresignedTtl = properties.presignedUrlTtl();
    }

    @Override
    public void upload(String objectKey, InputStream content, long contentLength, String contentType) {
        validateObjectKey(objectKey);
        Objects.requireNonNull(content, "content");
        if (contentLength < 0) {
            throw new IllegalArgumentException("contentLength must not be negative");
        }
        if (contentType == null || contentType.isBlank() || contentType.length() > 100) {
            throw new IllegalArgumentException("contentType must contain 1 to 100 characters");
        }
        ensureBucket();
        PutObjectRequest request = PutObjectRequest.builder()
                .bucket(bucket)
                .key(objectKey)
                .contentLength(contentLength)
                .contentType(contentType)
                .build();
        Path stagedFile = null;
        try {
            stagedFile = Files.createTempFile("read-in-upload-", ".tmp");
            try (OutputStream output = Files.newOutputStream(stagedFile)) {
                long copied = content.transferTo(output);
                if (copied != contentLength) {
                    throw new IOException("Upload stream length did not match declared content length");
                }
            }
            s3Client.putObject(request, RequestBody.fromFile(stagedFile));
        } catch (SdkException exception) {
            throw new StorageException("Unable to upload file", exception);
        } catch (IOException exception) {
            throw new StorageException("Unable to stage file for upload", exception);
        } finally {
            if (stagedFile != null) {
                try {
                    Files.deleteIfExists(stagedFile);
                } catch (IOException ignored) {
                    // Temporary upload files can be left for OS cleanup.
                }
            }
        }
    }

    @Override
    public StoredObject download(String objectKey) {
        validateObjectKey(objectKey);
        try {
            ResponseInputStream<GetObjectResponse> response = s3Client.getObject(
                    GetObjectRequest.builder().bucket(bucket).key(objectKey).build());
            GetObjectResponse metadata = response.response();
            return new StoredObject(response, metadata.contentLength(), metadata.contentType());
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404) {
                throw new StorageObjectNotFoundException(objectKey, exception);
            }
            throw new StorageException("Unable to download file", exception);
        } catch (SdkException exception) {
            throw new StorageException("Unable to download file", exception);
        }
    }

    @Override
    public void delete(String objectKey) {
        validateObjectKey(objectKey);
        try {
            s3Client.deleteObject(request -> request.bucket(bucket).key(objectKey));
        } catch (S3Exception exception) {
            if (exception.statusCode() == 404) {
                return;
            }
            throw new StorageException("Unable to delete file", exception);
        } catch (SdkException exception) {
            throw new StorageException("Unable to delete file", exception);
        }
    }

    @Override
    public URI createPresignedDownloadUrl(String objectKey) {
        return createPresignedDownloadUrl(objectKey, defaultPresignedTtl);
    }

    @Override
    public URI createPresignedDownloadUrl(String objectKey, Duration ttl) {
        validateObjectKey(objectKey);
        Duration effectiveTtl = ttl == null ? defaultPresignedTtl : ttl;
        if (effectiveTtl.isZero() || effectiveTtl.isNegative() || effectiveTtl.compareTo(MAX_PRESIGNED_TTL) > 0) {
            throw new IllegalArgumentException("Presigned URL TTL must be between 1 second and 7 days");
        }
        GetObjectPresignRequest request = GetObjectPresignRequest.builder()
                .signatureDuration(effectiveTtl)
                .getObjectRequest(GetObjectRequest.builder().bucket(bucket).key(objectKey).build())
                .build();
        return URI.create(presigner.presignGetObject(request).url().toString());
    }

    private void ensureBucket() {
        if (bucketReady) {
            return;
        }
        synchronized (bucketLock) {
            if (bucketReady) {
                return;
            }
            try {
                s3Client.headBucket(HeadBucketRequest.builder().bucket(bucket).build());
                bucketReady = true;
                return;
            } catch (S3Exception exception) {
                if (exception.statusCode() != 404) {
                    throw new StorageException("Unable to inspect file bucket", exception);
                }
            } catch (SdkException exception) {
                throw new StorageException("Unable to inspect file bucket", exception);
            }
            try {
                s3Client.createBucket(CreateBucketRequest.builder().bucket(bucket).build());
            } catch (S3Exception exception) {
                if (exception.statusCode() != 409) {
                    throw new StorageException("Unable to create file bucket", exception);
                }
            } catch (SdkException exception) {
                throw new StorageException("Unable to create file bucket", exception);
            }
            bucketReady = true;
        }
    }

    private void validateObjectKey(String objectKey) {
        if (objectKey == null || objectKey.isBlank()
                || objectKey.getBytes(StandardCharsets.UTF_8).length > MAX_OBJECT_KEY_BYTES
                || !objectKey.matches("[A-Za-z0-9][A-Za-z0-9._/-]*")
                || objectKey.contains("..")
                || objectKey.contains("//")) {
            throw new IllegalArgumentException("Invalid storage object key");
        }
    }
}
