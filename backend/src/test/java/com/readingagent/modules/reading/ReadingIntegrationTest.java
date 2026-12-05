package com.readingagent.modules.reading;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.common.storage.StorageObjectNotFoundException;
import com.readingagent.common.storage.StoredObject;
import io.jsonwebtoken.Jwts;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class ReadingIntegrationTest {
    private static final String S3_ACCESS_KEY = "read_in_test_access";
    private static final String S3_SECRET_KEY = "read_in_test_secret";
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();
    private static final ZoneId USER_ZONE = ZoneId.of("Asia/Shanghai");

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
        registry.add("storage.s3.bucket", () -> "read-in-reading-final-test");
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
    void fullReadingLifecycleIsolatedBetweenUsersAndCleansUpWithBook() throws Exception {
        AuthenticatedUser userA = registerAndLogin("read_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("read_b_" + shortId());
        Long bookA = uploadBook(userA.token(), "Reading lifecycle");
        uploadedObjectKey = jdbc.queryForObject(
                "SELECT object_key FROM books WHERE id = ?", String.class, bookA);

        OffsetDateTime firstUpdate = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(4);
        updateProgress(userA.token(), bookA, "epubcfi(/6/14!/4/2/1:0)", 35.0, firstUpdate)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(35.0));
        assertThat(bookStatus(bookA)).isEqualTo("READING");

        OffsetDateTime latestUpdate = firstUpdate.plusMinutes(1);
        updateProgress(userA.token(), bookA, "epubcfi(/6/14!/4/2/1:8)", 100.0, latestUpdate)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(100.0));
        assertThat(bookStatus(bookA)).isEqualTo("FINISHED");

        updateProgress(userA.token(), bookA, "epubcfi(/6/14!/4/2/1:0)", 10.0,
                firstUpdate.minusMinutes(1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.progressPercent").value(100.0));
        assertThat(bookStatus(bookA)).isEqualTo("FINISHED");

        LocalDate today = LocalDate.now(USER_ZONE);
        OffsetDateTime startedAt = today.atTime(0, 1).atZone(USER_ZONE).toOffsetDateTime();
        UUID sessionOne = UUID.randomUUID();
        recordSession(userA.token(), bookA, sessionOne, startedAt, 120);
        recordSession(userA.token(), bookA, sessionOne, startedAt, 120);
        recordSession(userA.token(), bookA, UUID.randomUUID(), startedAt.plusMinutes(5), 180);

        mvc.perform(get("/api/reading/stats/summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalSeconds").value(300))
                .andExpect(jsonPath("$.data.todaySeconds").value(300))
                .andExpect(jsonPath("$.data.totalSessions").value(2));
        mvc.perform(get("/api/reading/stats/heatmap").param("days", "1")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(1))
                .andExpect(jsonPath("$.data[0].date").value(today.toString()))
                .andExpect(jsonPath("$.data[0].totalSeconds").value(300));

        updateProgress(userB.token(), bookA, "epubcfi(/6/2)", 50.0, latestUpdate.plusMinutes(1))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{bookId}/progress", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/books/{bookId}/sessions", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(UUID.randomUUID(), startedAt, 60)))
                .andExpect(status().isNotFound());

        mvc.perform(delete("/api/books/{id}", bookA)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk());
        assertThat(count("reading_progress", bookA)).isZero();
        assertThat(count("reading_sessions", bookA)).isZero();
        assertThatThrownBy(() -> storage.download(uploadedObjectKey))
                .isInstanceOf(StorageObjectNotFoundException.class);

        mvc.perform(get("/api/reading/stats/summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.totalSeconds").value(0))
                .andExpect(jsonPath("$.data.totalSessions").value(0));
    }

    private org.springframework.test.web.servlet.ResultActions updateProgress(
            String token, Long bookId, String cfi, double percent, OffsetDateTime timestamp)
            throws Exception {
        return mvc.perform(put("/api/books/{bookId}/progress", bookId)
                .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(Map.of(
                        "cfi", cfi,
                        "progressPercent", percent,
                        "clientUpdatedAt", timestamp.toString()))));
    }

    private void recordSession(String token, Long bookId, UUID clientSessionId,
                               OffsetDateTime startedAt, int duration) throws Exception {
        mvc.perform(post("/api/books/{bookId}/sessions", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(sessionBody(clientSessionId, startedAt, duration)))
                .andExpect(status().isOk());
    }

    private String sessionBody(UUID clientSessionId, OffsetDateTime startedAt, int duration)
            throws Exception {
        return json.writeValueAsString(Map.of(
                "clientSessionId", clientSessionId.toString(),
                "startedAt", startedAt.toString(),
                "readDate", startedAt.toLocalDate().toString(),
                "durationSeconds", duration));
    }

    private Long uploadBook(String token, String title) throws Exception {
        var result = mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", title + ".epub",
                                "application/epub+zip", minimalEpub(title)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(result.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
    }

    private String bookStatus(Long bookId) {
        return jdbc.queryForObject("SELECT reading_status FROM books WHERE id = ?",
                String.class, bookId);
    }

    private long count(String table, Long bookId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE book_id = ?",
                Long.class, bookId);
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
