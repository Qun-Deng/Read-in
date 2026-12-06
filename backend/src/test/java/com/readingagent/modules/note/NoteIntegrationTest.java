package com.readingagent.modules.note;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.common.storage.StorageObjectNotFoundException;
import io.jsonwebtoken.Jwts;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class NoteIntegrationTest {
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
        registry.add("storage.s3.bucket", () -> "read-in-note-final-test");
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
    void fullNoteLifecycleIsUserIsolatedAndCascadesWithBook() throws Exception {
        AuthenticatedUser userA = registerAndLogin("note_f_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("note_f_b_" + shortId());
        Long bookId = uploadBook(userA.token(), "Final note book");
        uploadedObjectKey = jdbc.queryForObject(
                "SELECT object_key FROM books WHERE id = ?", String.class, bookId);
        Long noteId = createNote(userA.token(), bookId, "First note");

        mvc.perform(get("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].noteContent").value("First note"))
                .andExpect(jsonPath("$.data.records[0].chapterTitle").value("Chapter One"))
                .andExpect(jsonPath("$.data.records[0].color").value("YELLOW"));

        mvc.perform(patch("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "noteContent", "Updated note",
                                "color", "GREEN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.noteContent").value("Updated note"))
                .andExpect(jsonPath("$.data.color").value("GREEN"));

        mvc.perform(post("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(noteBody("epubcfi(/6/14)", "Foreign quote", "Foreign", "BLUE")))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("noteContent", "Hijacked", "color", "RED"))))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());
        assertThat(noteContent(noteId)).isEqualTo("Updated note");

        mvc.perform(delete("/api/notes/{noteId}", noteId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk());
        assertThat(noteCountForBook(bookId)).isZero();

        createNote(userA.token(), bookId, "Cascade note");
        mvc.perform(delete("/api/books/{id}", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk());
        assertThat(noteCountForBook(bookId)).isZero();
        assertThatThrownBy(() -> storage.download(uploadedObjectKey))
                .isInstanceOf(StorageObjectNotFoundException.class);
    }

    private Long createNote(String token, Long bookId, String content) throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("cfiRange", "epubcfi(/6/14!/4/2/1:0)");
        body.put("quoteText", "Quoted text");
        body.put("chapterTitle", "Chapter One");
        body.put("noteContent", content);
        body.put("color", "YELLOW");
        var response = mvc.perform(post("/api/books/{bookId}/notes", bookId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(response.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
    }

    private String noteBody(String cfiRange, String quoteText, String noteContent, String color)
            throws Exception {
        var body = new LinkedHashMap<String, Object>();
        body.put("cfiRange", cfiRange);
        body.put("quoteText", quoteText);
        body.put("noteContent", noteContent);
        body.put("color", color);
        return json.writeValueAsString(body);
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

    private String noteContent(Long noteId) {
        return jdbc.queryForObject(
                "SELECT content FROM reading_notes WHERE id = ?", String.class, noteId);
    }

    private long noteCountForBook(Long bookId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM reading_notes WHERE book_id = ?", Long.class, bookId);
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
