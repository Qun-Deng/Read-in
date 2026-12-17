package com.readingagent.modules.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.storage.FileStorageService;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.pipeline.messaging.BookParseMessage;
import com.readingagent.modules.pipeline.parser.EpubParserService;
import com.readingagent.modules.pipeline.service.PipelineProcessor;
import io.jsonwebtoken.Jwts;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "pipeline.worker.enabled=true")
@AutoConfigureMockMvc
@Testcontainers
class PipelineIntegrationTest {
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
        registry.add("storage.s3.bucket", () -> "read-in-pipeline-final-test");
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired FileStorageService storage;
    @Autowired PipelineProcessor processor;
    @Autowired com.readingagent.modules.pipeline.service.ParseJobRecoveryRunner recovery;

    @MockitoBean EmbeddingClient embeddingClient;
    @MockitoSpyBean EpubParserService parser;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Set<Long> userIds = new HashSet<>();
    private final Set<String> storedObjectKeys = new HashSet<>();

    @BeforeEach
    void setUpEmbeddingMetadata() {
        when(embeddingClient.modelName()).thenReturn("test-embedding");
        when(embeddingClient.dimensions()).thenReturn(1536);
    }

    @AfterEach
    void cleanUp() {
        executor.shutdownNow();
        storedObjectKeys.forEach(objectKey -> {
            try {
                storage.delete(objectKey);
            } catch (RuntimeException ignored) {
                // The book deletion path may already have removed the object.
            }
        });
        userIds.forEach(userId -> jdbc.update("DELETE FROM books WHERE user_id = ?", userId));
        userIds.forEach(userId -> jdbc.update("DELETE FROM users WHERE id = ?", userId));
    }

    @Test
    void processesPipelineOnceAndPersistsOwnedReadyIndex() throws Exception {
        AuthenticatedUser user = registerAndLogin("pipeline_a_" + shortId());
        Long bookId = uploadBook(user.token(), "Pipeline Book");
        Long jobId = parseJobId(bookId);
        BookParseMessage message = new BookParseMessage(bookId, user.id(), jobId);
        String objectKey = objectKey(bookId);

        assertThat(jobStatus(bookId)).isEqualTo("PENDING");

        CountDownLatch parsingStarted = new CountDownLatch(1);
        CountDownLatch releaseParsing = new CountDownLatch(1);
        CountDownLatch indexingStarted = new CountDownLatch(1);
        CountDownLatch releaseIndexing = new CountDownLatch(1);

        doAnswer(invocation -> {
            parsingStarted.countDown();
            assertThat(releaseParsing.await(15, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(parser).parse(any(InputStream.class));
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            indexingStarted.countDown();
            assertThat(releaseIndexing.await(15, TimeUnit.SECONDS)).isTrue();
            return vectorsFor(invocation.getArgument(0));
        });

        Future<?> processing = executor.submit(() -> processor.process(message));
        try {
            await(parsingStarted);
            assertThat(jobStatus(bookId)).isEqualTo("PARSING");
            releaseParsing.countDown();

            await(indexingStarted);
            assertThat(jobStatus(bookId)).isEqualTo("INDEXING");
            releaseIndexing.countDown();
            processing.get(20, TimeUnit.SECONDS);
        } finally {
            releaseParsing.countDown();
            releaseIndexing.countDown();
        }

        long chunkCount = chunkCount(bookId);
        assertThat(chunkCount).isPositive();
        assertThat(jobStatus(bookId)).isEqualTo("READY");
        assertThat(jobTotalChunks(bookId)).isEqualTo(chunkCount);
        assertThat(jobOwner(bookId)).isEqualTo(user.id());
        assertThat(chunkOwners(bookId)).containsExactly(user.id());

        processor.process(message);

        assertThat(chunkCount(bookId)).isEqualTo(chunkCount);
        verify(parser, times(1)).parse(any(InputStream.class));
        verify(embeddingClient, times(1)).embed(anyList());
        assertThat(objectKey(bookId)).isEqualTo(objectKey);
        assertThat(storedObjectKeys).contains(objectKey);
    }

    @Test
    void resumedWorkerCannotReplaceRecoveredIndexEvenAfterLateEmbeddingResponse() throws Exception {
        var reader=registerAndLogin("pipe_race_"+shortId());
        long book=uploadBook(reader.token(),"Recovery");
        long job=parseJobId(book);
        var message=new BookParseMessage(book,reader.id(),job);
        var entered=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        when(embeddingClient.embed(anyList())).thenAnswer(invocation->{
            entered.countDown();
            assertThat(resume.await(20,TimeUnit.SECONDS)).isTrue();
            return vectorsFor(invocation.getArgument(0));
        }).thenAnswer(invocation->vectorsFor(invocation.getArgument(0)));
        var old=executor.submit(()->processor.process(message));
        try {
            await(entered);
            jdbc.update("UPDATE parse_jobs SET updated_at=now()-interval '1 hour' WHERE id=?",job);
            processor.renewJobs();
            assertThat(recovery.recoverStaleJobs()).isZero();
            jdbc.update("UPDATE parse_jobs SET updated_at=now()-interval '1 hour' WHERE id=?",job);
            assertThat(recovery.recoverStaleJobs()).isOne();
            processor.process(message);
            assertThat(jobStatus(book)).isEqualTo("READY");
            var ids=jdbc.queryForList("SELECT id FROM book_chunks WHERE book_id=? ORDER BY id",Long.class,book);
            assertThat(ids).isNotEmpty();
            resume.countDown();
            old.get(15,TimeUnit.SECONDS);
            assertThat(jdbc.queryForList("SELECT id FROM book_chunks WHERE book_id=? ORDER BY id",Long.class,book))
                    .isEqualTo(ids);
            assertThat(jdbc.queryForObject("SELECT attempt_count FROM parse_jobs WHERE id=?",Integer.class,job)).isEqualTo(2);
        } finally { resume.countDown(); }
    }

    @Test
    void deletingBookDuringIndexingLeavesNoChunksOrJob() throws Exception {
        AuthenticatedUser user = registerAndLogin("pipe_del_" + shortId());
        Long bookId = uploadBook(user.token(), "Deleted Mid Pipeline");
        Long jobId = parseJobId(bookId);
        BookParseMessage message = new BookParseMessage(bookId, user.id(), jobId);

        CountDownLatch indexingStarted = new CountDownLatch(1);
        CountDownLatch releaseIndexing = new CountDownLatch(1);
        when(embeddingClient.embed(anyList())).thenAnswer(invocation -> {
            indexingStarted.countDown();
            assertThat(releaseIndexing.await(15, TimeUnit.SECONDS)).isTrue();
            return vectorsFor(invocation.getArgument(0));
        });

        Future<?> processing = executor.submit(() -> processor.process(message));
        try {
            await(indexingStarted);
            assertThat(jobStatus(bookId)).isEqualTo("INDEXING");

            mvc.perform(delete("/api/books/{bookId}", bookId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user.token()))
                    .andExpect(status().isOk());

            releaseIndexing.countDown();
            processing.get(20, TimeUnit.SECONDS);
        } finally {
            releaseIndexing.countDown();
        }

        assertThat(bookCount(bookId)).isZero();
        assertThat(parseJobCount(bookId)).isZero();
        assertThat(chunkCount(bookId)).isZero();
    }

    private List<float[]> vectorsFor(List<String> texts) {
        return texts.stream().map(text -> new float[1536]).toList();
    }

    private void await(CountDownLatch latch) throws InterruptedException {
        assertThat(latch.await(15, TimeUnit.SECONDS)).isTrue();
    }

    private Long uploadBook(String token, String title) throws Exception {
        var response = mvc.perform(multipart("/api/books/upload")
                        .file(new MockMultipartFile(
                                "file", title + ".epub", "application/epub+zip", epub(title)))
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn();
        Long bookId = json.readTree(response.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
        storedObjectKeys.add(objectKey(bookId));
        return bookId;
    }

    private AuthenticatedUser registerAndLogin(String username) throws Exception {
        String body = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        Long userId = data.path("userId").asLong();
        userIds.add(userId);
        return new AuthenticatedUser(userId, data.path("token").asText());
    }

    private String objectKey(Long bookId) {
        return jdbc.queryForObject("SELECT object_key FROM books WHERE id = ?", String.class, bookId);
    }

    private Long parseJobId(Long bookId) {
        return jdbc.queryForObject(
                "SELECT id FROM parse_jobs WHERE book_id = ?", Long.class, bookId);
    }

    private String jobStatus(Long bookId) {
        return jdbc.queryForObject(
                "SELECT status FROM parse_jobs WHERE book_id = ?", String.class, bookId);
    }

    private long jobTotalChunks(Long bookId) {
        return jdbc.queryForObject(
                "SELECT total_chunks FROM parse_jobs WHERE book_id = ?", Long.class, bookId);
    }

    private Long jobOwner(Long bookId) {
        return jdbc.queryForObject(
                "SELECT user_id FROM parse_jobs WHERE book_id = ?", Long.class, bookId);
    }

    private List<Long> chunkOwners(Long bookId) {
        return jdbc.queryForList(
                "SELECT DISTINCT user_id FROM book_chunks WHERE book_id = ?", Long.class, bookId);
    }

    private long chunkCount(Long bookId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM book_chunks WHERE book_id = ?", Long.class, bookId);
    }

    private long parseJobCount(Long bookId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM parse_jobs WHERE book_id = ?", Long.class, bookId);
    }

    private long bookCount(Long bookId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM books WHERE id = ?", Long.class, bookId);
    }

    private byte[] epub(String title) throws Exception {
        String container = """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf"
                              media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """;
        String opf = """
                <?xml version="1.0" encoding="UTF-8"?>
                <package xmlns="http://www.idpf.org/2007/opf"
                         xmlns:dc="http://purl.org/dc/elements/1.1/"
                         version="3.0" unique-identifier="book-id">
                  <metadata>
                    <dc:identifier id="book-id">%s</dc:identifier>
                    <dc:title>%s</dc:title>
                  </metadata>
                  <manifest>
                    <item id="chapter" href="chapter.xhtml"
                          media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="chapter"/>
                  </spine>
                </package>
                """.formatted(shortId(), title);
        String chapter = """
                <?xml version="1.0" encoding="UTF-8"?>
                <html xmlns="http://www.w3.org/1999/xhtml">
                  <head><title>%s</title></head>
                  <body>
                    <h1>%s</h1>
                    <p>This chapter supplies deterministic source text for pipeline integration testing.</p>
                  </body>
                </html>
                """.formatted(title, title);

        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeStored(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII));
            writeEntry(zip, "META-INF/container.xml", container.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/content.opf", opf.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/chapter.xhtml", chapter.getBytes(StandardCharsets.UTF_8));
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
