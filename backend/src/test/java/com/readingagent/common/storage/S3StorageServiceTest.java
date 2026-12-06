package com.readingagent.common.storage;

import com.readingagent.config.S3StorageProperties;
import com.readingagent.config.S3StorageConfig;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Testcontainers
class S3StorageServiceTest {
    private static final String ACCESS_KEY = "read_in_test_access";
    private static final String SECRET_KEY = "read_in_test_secret";
    private static final String BUCKET = "read-in-books-test";

    @Container
    static final GenericContainer<?> SEAWEEDFS = new GenericContainer<>("chrislusf/seaweedfs:4.56")
            .withCommand("server", "-dir=/data", "-s3", "-s3.port=8333",
                    "-s3.config=/etc/seaweedfs/s3.json")
            .withExposedPorts(8333)
            .withCopyFileToContainer(
                    MountableFile.forClasspathResource("seaweedfs/s3.json"),
                    "/etc/seaweedfs/s3.json")
            .waitingFor(Wait.forListeningPort().withStartupTimeout(Duration.ofSeconds(90)));

    private static S3Client s3Client;
    private static S3Presigner presigner;
    private static S3StorageService storage;

    @BeforeAll
    static void setUp() {
        URI endpoint = URI.create("http://" + SEAWEEDFS.getHost() + ":" + SEAWEEDFS.getMappedPort(8333));
        var properties = new S3StorageProperties(endpoint, ACCESS_KEY, SECRET_KEY, BUCKET,
                "us-east-1", true, Duration.ofMinutes(5));
        var config = new S3StorageConfig();
        s3Client = config.s3Client(properties);
        presigner = config.s3Presigner(properties);
        storage = new S3StorageService(s3Client, presigner, properties);
    }

    @AfterAll
    static void tearDown() {
        if (presigner != null) {
            presigner.close();
        }
        if (s3Client != null) {
            s3Client.close();
        }
    }

    @Test
    void uploadsDownloadsPresignsAndDeletesObject() throws Exception {
        byte[] original = "EPUB fixture bytes".getBytes(StandardCharsets.UTF_8);
        String objectKey = "books/fixture.epub";

        storage.upload(objectKey, nonMarkable(original), original.length, "application/epub+zip");

        try (StoredObject downloaded = storage.download(objectKey)) {
            assertThat(downloaded.contentLength()).isEqualTo(original.length);
            assertThat(downloaded.contentType()).isEqualTo("application/epub+zip");
            assertThat(downloaded.stream().readAllBytes()).isEqualTo(original);
        }

        URI url = storage.createPresignedDownloadUrl(objectKey, Duration.ofMinutes(2));
        HttpResponse<byte[]> response = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(url).GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).isEqualTo(original);

        storage.delete(objectKey);
        storage.delete(objectKey);
        assertThatThrownBy(() -> storage.download(objectKey))
                .isInstanceOf(StorageObjectNotFoundException.class);
    }

    @Test
    void rejectsUnsafeObjectKeysAndInvalidTtl() {
        assertThatThrownBy(() -> storage.upload("../escape", new ByteArrayInputStream(new byte[1]), 1,
                "application/epub+zip")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.createPresignedDownloadUrl("books/book.epub", Duration.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> storage.createPresignedDownloadUrl("books/book.epub", Duration.ofDays(8)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private InputStream nonMarkable(byte[] content) {
        return new FilterInputStream(new ByteArrayInputStream(content)) {
            @Override
            public boolean markSupported() {
                return false;
            }
        };
    }
}
