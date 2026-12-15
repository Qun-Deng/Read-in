package com.readingagent.modules.book;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.common.storage.StorageObjectNotFoundException;
import com.readingagent.common.storage.StoredObject;
import io.jsonwebtoken.Jwts;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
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
import org.springframework.http.MediaType;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class BookIntegrationTest {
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
        registry.add("storage.s3.bucket", () -> "read-in-book-final-test");
        registry.add("storage.s3.presigned-url-ttl", () -> "PT15M");
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired FileStorageService storage;
    @Autowired jakarta.servlet.MultipartConfigElement multipartConfig;

    @Test
    void allowsLargeEpubWithBoundedMultipartOverhead() {
        assertThat(multipartConfig.getMaxFileSize()).isEqualTo(200L * 1024 * 1024);
        assertThat(multipartConfig.getMaxRequestSize()).isEqualTo(201L * 1024 * 1024);
    }

    private final Set<String> storedObjectKeys = new HashSet<>();

    @AfterEach
    void cleanStorageObjects() {
        storedObjectKeys.forEach(storage::delete);
    }

    @Test
    void fullLifecycleEnforcesUserDeduplicationAndOwnershipIsolation() throws Exception {
        AuthenticatedUser userA = registerAndLogin("final_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("final_b_" + shortId());
        byte[] content = minimalEpub("Shared content");

        Long bookA = uploadBook(userA.token(), "Owner A", content);
        String objectA = storedObjectKeysFor(bookA);
        mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", "Renamed.epub",
                                "application/epub+zip", content))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("\u8be5\u4e66\u7c4d\u5df2\u5728\u4e66\u67b6\u4e2d"));

        Long bookB = uploadBook(userB.token(), "Owner B", content);
        String objectB = storedObjectKeysFor(bookB);
        assertThat(objectA).isNotEqualTo(objectB);

        mvc.perform(get("/api/books")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].title").value("Owner A"));
        mvc.perform(get("/api/books")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].title").value("Owner B"));

        mvc.perform(get("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.title").value("Owner A"));
        var streamedFile = mvc.perform(get("/api/books/{id}/file", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(streamedFile))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "application/epub+zip"))
                .andExpect(content().bytes(content));

        mvc.perform(patch("/api/books/{id}/status", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "FINISHED"))))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{id}/url", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{id}/file", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());

        assertThat(bookCount(bookA)).isEqualTo(1);
        try (StoredObject stored = storage.download(objectA);
             StoredObject other = storage.download(objectB)) {
            assertThat(stored.contentLength()).isPositive();
            assertThat(other.contentLength()).isPositive();
        }

        mvc.perform(patch("/api/books/{id}/status", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "READING"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("READING"));

        var urlResponse = mvc.perform(get("/api/books/{id}/url", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andReturn();
        URI downloadUrl = URI.create(json.readTree(urlResponse.getResponse().getContentAsByteArray())
                .path("data").path("url").asText());
        HttpResponse<byte[]> download = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(downloadUrl).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(content);

        mvc.perform(delete("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk());
        assertThat(bookCount(bookA)).isZero();
        assertThatThrownBy(() -> storage.download(objectA))
                .isInstanceOf(StorageObjectNotFoundException.class);
        mvc.perform(get("/api/books")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(0));

        mvc.perform(get("/api/books")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].title").value("Owner B"));
        try (StoredObject other = storage.download(objectB)) {
            assertThat(other.contentLength()).isPositive();
        }
    }

    private Long uploadBook(String token, String filename, byte[] content) throws Exception {
        var result = mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", filename + ".epub",
                                "application/epub+zip", content))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
    }

    private String storedObjectKeysFor(Long bookId) {
        String key = jdbc.queryForObject(
                "SELECT object_key FROM books WHERE id = ?", String.class, bookId);
        storedObjectKeys.add(key);
        return key;
    }

    private long bookCount(Long bookId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM books WHERE id = ?", Long.class, bookId);
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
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
        String opf = "<package><metadata><dc:title xmlns:dc=\"http://purl.org/dc/elements/1.1/\">"
                + title + "</dc:title></metadata></package>";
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

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }

    private record AuthenticatedUser(Long id, String token) {
    }
}
