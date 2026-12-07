package com.readingagent.modules.book;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.common.storage.StoredObject;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;
import io.jsonwebtoken.Jwts;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class BookUploadIntegrationTest {
    private static final String S3_ACCESS_KEY = "read_in_test_access";
    private static final String S3_SECRET_KEY = "read_in_test_secret";
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @Container
    static final GenericContainer<?> SEAWEEDFS = new GenericContainer<>("chrislusf/seaweedfs:4.56")
            .withCommand("server", "-dir=/data", "-s3", "-s3.port=8333",
                    "-s3.config=/etc/seaweedfs/s3.json")
            .withExposedPorts(8333)
            .withCopyFileToContainer(
                    MountableFile.forClasspathResource("seaweedfs/s3.json"),
                    "/etc/seaweedfs/s3.json")
            .waitingFor(Wait.forListeningPort());

    @DynamicPropertySource
    static void testProperties(DynamicPropertyRegistry registry) {
        URI endpoint = URI.create("http://" + SEAWEEDFS.getHost() + ":" + SEAWEEDFS.getMappedPort(8333));
        registry.add("storage.s3.endpoint", endpoint::toString);
        registry.add("storage.s3.access-key", () -> S3_ACCESS_KEY);
        registry.add("storage.s3.secret-key", () -> S3_SECRET_KEY);
        registry.add("storage.s3.bucket", () -> "read-in-book-upload-test");
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired FileStorageService storage;

    private String uploadedObjectKey;

    @AfterEach
    void cleanStorageObject() {
        if (uploadedObjectKey != null) {
            storage.delete(uploadedObjectKey);
        }
    }

    @Test
    void uploadsValidEpubForCurrentUserAndRejectsDuplicateContent() throws Exception {
        String username = "uploader_" + UUID.randomUUID().toString().substring(0, 8);
        String token = registerAndLogin(username);
        byte[] epub = minimalEpub("Upload test");

        mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", "Upload test.epub",
                                "application/epub+zip", epub))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.title").value("Upload test"))
                .andExpect(jsonPath("$.data.author").value("Test Author"))
                .andExpect(jsonPath("$.data.status").value("UNREAD"))
                .andExpect(jsonPath("$.data.objectKey").doesNotExist())
                .andExpect(jsonPath("$.data.fileHash").doesNotExist());

        var book = jdbc.queryForMap(
                "SELECT user_id, object_key, file_hash, file_size, content_type FROM books WHERE title = ?",
                "Upload test");
        uploadedObjectKey = (String) book.get("object_key");
        assertThat(uploadedObjectKey).matches("books/\\d+/[0-9a-f-]{36}\\.epub");
        assertThat(book.get("file_hash")).isEqualTo(sha256(epub));
        assertThat(((Number) book.get("file_size")).longValue()).isEqualTo(epub.length);
        assertThat(book.get("content_type")).isEqualTo("application/epub+zip");
        try (StoredObject stored = storage.download(uploadedObjectKey)) {
            assertThat(stored.stream().readAllBytes()).isEqualTo(epub);
        }

        mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", "Renamed.epub",
                                "application/epub+zip", epub))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("\u8be5\u4e66\u7c4d\u5df2\u5728\u4e66\u67b6\u4e2d"));
        assertThat(jdbc.queryForObject(
                "SELECT COUNT(*) FROM books WHERE user_id = (SELECT id FROM users WHERE username = ?)",
                Long.class, username)).isEqualTo(1L);
    }

    @Test
    void rejectsUnauthenticatedAndDisguisedEpubUploads() throws Exception {
        byte[] fakeEpub = "PK-not-a-zip".getBytes(StandardCharsets.UTF_8);
        mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", "fake.epub",
                                "application/epub+zip", fakeEpub)))
                .andExpect(status().isUnauthorized());

        String token = registerAndLogin("validator_" + UUID.randomUUID().toString().substring(0, 8));
        mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", "fake.epub",
                                "application/epub+zip", fakeEpub))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM books", Long.class)).isZero();
    }

    private String registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(
                java.util.Map.of("username", username, "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType("application/json").content(body))
                .andExpect(status().isOk());
        var result = mvc.perform(post("/api/auth/login").contentType("application/json").content(body))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray())
                .path("data").path("token").asText();
    }

    private byte[] minimalEpub(String title) throws Exception {
        String container = """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """;
        String opf = "<package><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:title>"
                + title + "</dc:title><dc:creator>Test Author</dc:creator></metadata></package>";
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeStored(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII));
            writeEntry(zip, "META-INF/container.xml", container.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/content.opf", opf.getBytes(StandardCharsets.UTF_8));
            zip.finish();
            return output.toByteArray();
        }
    }

    private void writeStored(ZipOutputStream zip, String name, byte[] content) throws Exception {
        CRC32 crc = new CRC32();
        crc.update(content);
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(content.length);
        entry.setCompressedSize(content.length);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    private void writeEntry(ZipOutputStream zip, String name, byte[] content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }

    private String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
