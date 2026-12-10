package com.readingagent.modules.book;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.storage.FileStorageService;
import io.jsonwebtoken.Jwts;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Testcontainers
@Transactional
class BookDownloadUrlIntegrationTest {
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
        registry.add("storage.s3.bucket", () -> "read-in-book-url-test");
        registry.add("storage.s3.presigned-url-ttl", () -> "PT15M");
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
    void returnsWorkingFifteenMinuteUrlOnlyForBookOwner() throws Exception {
        AuthenticatedUser userA = registerAndLogin("url_a_" + shortId());
        AuthenticatedUser userB = registerAndLogin("url_b_" + shortId());
        UploadedBook uploaded = uploadBook(userA.token(), "URL test");
        uploadedObjectKey = jdbc.queryForObject(
                "SELECT object_key FROM books WHERE id = ?", String.class, uploaded.id());

        mvc.perform(get("/api/books/{id}/url", uploaded.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userB.token()))
                .andExpect(status().isNotFound());

        var response = mvc.perform(get("/api/books/{id}/url", uploaded.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + userA.token()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.url").isString())
                .andReturn();
        URI signedUrl = URI.create(json.readTree(response.getResponse().getContentAsByteArray())
                .path("data").path("url").asText());
        assertThat(signedUrl.getQuery()).contains("X-Amz-Expires=900");

        HttpResponse<byte[]> download = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(signedUrl).GET().build(),
                HttpResponse.BodyHandlers.ofByteArray());
        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(uploaded.content());
    }

    @Test
    void rejectsUnauthenticatedInvalidAndMissingBookUrlRequests() throws Exception {
        mvc.perform(get("/api/books/{id}/url", 1))
                .andExpect(status().isUnauthorized());

        AuthenticatedUser user = registerAndLogin("url_q_" + shortId());
        mvc.perform(get("/api/books/{id}/url", 999999)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/books/not-a-number/url")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void servesBookFileWithEtagSupportsConditional304AndMapsMissingObjectTo404() throws Exception {
        AuthenticatedUser user = registerAndLogin("file_etag_" + shortId());
        UploadedBook uploaded = uploadBook(user.token(), "ETag test");
        uploadedObjectKey = jdbc.queryForObject(
                "SELECT object_key FROM books WHERE id = ?", String.class, uploaded.id());

        var started = mvc.perform(get("/api/books/{id}/file", uploaded.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(request().asyncStarted())
                .andReturn();
        var first = mvc.perform(asyncDispatch(started))
                .andExpect(status().isOk())
                .andExpect(header().exists(HttpHeaders.ETAG))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "private, no-cache"))
                .andExpect(content().bytes(uploaded.content()))
                .andReturn();
        String etag = first.getResponse().getHeader(HttpHeaders.ETAG);
        assertThat(etag).startsWith("\"").endsWith("\"");

        mvc.perform(get("/api/books/{id}/file", uploaded.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token())
                        .header(HttpHeaders.IF_NONE_MATCH, etag))
                .andExpect(status().isNotModified())
                .andExpect(header().string(HttpHeaders.ETAG, etag));

        storage.delete(uploadedObjectKey);
        uploadedObjectKey = null;

        mvc.perform(get("/api/books/{id}/file", uploaded.id())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    private UploadedBook uploadBook(String token, String title) throws Exception {
        byte[] epub = minimalEpub(title);
        var result = mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile("file", title + ".epub",
                                "application/epub+zip", epub))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        Long id = json.readTree(result.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
        return new UploadedBook(id, epub);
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

    private record UploadedBook(Long id, byte[] content) {
    }
}
