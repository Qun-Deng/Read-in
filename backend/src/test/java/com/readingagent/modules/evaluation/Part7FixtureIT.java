package com.readingagent.modules.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.config.EpubUploadConfig;
import com.readingagent.config.S3StorageConfig;
import com.readingagent.config.S3StorageProperties;
import com.readingagent.modules.auth.model.dto.LoginRequest;
import jakarta.validation.Validation;
import com.readingagent.modules.book.service.EpubFileValidator;
import com.readingagent.modules.pipeline.indexing.ChunkIndexWriter;
import com.readingagent.modules.pipeline.parser.EpubParserService;
import com.readingagent.modules.pipeline.parser.ParsedChunk;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.unit.DataSize;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Local-only fixture adapter. No application context, schedulers, queues, model clients or outbox.
 * The launcher owns both stores; neither endpoint accepts a production configuration override.
 */
@EnabledIfSystemProperty(named = "part7.action", matches = "init|restore|verify|snapshot")
class Part7FixtureIT {
    private static final String LEXICAL = ChunkIndexWriter.LEXICAL_ONLY_MODEL;
    private static final String MIME = "application/epub+zip";
    private final ObjectMapper json = new ObjectMapper();
    private final BCryptPasswordEncoder passwords = new BCryptPasswordEncoder();
    private final Path spec = Path.of("../eval/part7");
    private JdbcTemplate db;
    private S3Client storage;
    private String bucket;

    record Edition(String id, String title, long bytes, String sha256, String mapSha256, String split,
                   int spines, int toc, int[][] bodyRanges, String firstBodyId) {}
    record Corpus(String version, List<Edition> books) {}
    record Book(long id, Edition edition, JsonNode position, Map<Integer, List<ParsedChunk>> chapters) {}

    @Test
    void prepareOrVerify() throws Exception {
        String mode = System.getenv("READIN_EVAL_MODE");
        assertThat(mode).isIn("dev", "full");
        boolean full = mode.equals("full");
        String action = System.getProperty("part7.action");
        Path home = Path.of(System.getenv("READIN_EVAL_HOME"));
        JsonNode access = json.readTree(home.resolve(mode).resolve("access.json").toFile());
        try (var factory = Validation.buildDefaultValidatorFactory()) {
            for (var account : access.required("users").properties()) {
                var login = new LoginRequest(account.getKey(), account.getValue().asText());
                assertThat(factory.getValidator().validate(login).isEmpty()).as("Login DTO constraints").isTrue();
            }
        }
        var corpus = json.readValue(spec.resolve("manifest.json").toFile(), Corpus.class);
        var readers = json.readTree(spec.resolve("readers.json").toFile());
        String name = "readin_eval_" + mode;
        bucket = "readin-eval-" + mode;
        var source = new DriverManagerDataSource("jdbc:postgresql://127.0.0.1:" + (full ? 15438 : 15437)
                + "/" + name + "?reWriteBatchedInserts=true", "eval_owner", access.required("db").asText());
        db = new JdbcTemplate(source);
        assertThat(db.queryForObject("SELECT current_database() || ':' || current_user", String.class))
                .isEqualTo(name + ":eval_owner");
        var config = Flyway.configure().dataSource(source);
        // Sealed source snapshots stay immutable. The run harness migrates the isolated clone only.
        if (!action.equals("init") && Integer.valueOf(42).equals(db.queryForObject(
                "SELECT max(version::int) FROM flyway_schema_history WHERE success",Integer.class))) {
            config.target("42");
        }
        var flyway = config.load();
        if (action.equals("init")) flyway.migrate();
        flyway.validate();
        var properties = new S3StorageProperties(URI.create("http://127.0.0.1:" + (full ? 18338 : 18337)),
                name, access.required("s3").asText(), bucket, "us-east-1", true, Duration.ofMinutes(5));
        try (var client = new S3StorageConfig().s3Client(properties)) {
            storage = client;
            if (action.equals("init")) {
                assertThat(db.queryForObject("SELECT count(*) FROM users", Integer.class))
                        .as("Not empty. Use restore, not init.").isZero();
                if (storage.listBuckets().buckets().stream().noneMatch(b -> bucket.equals(b.name()))) {
                    storage.createBucket(b -> b.bucket(bucket));
                }
            }
            new TransactionTemplate(new DataSourceTransactionManager(source)).executeWithoutResult(tx -> {
                for (var profile : readers.properties()) {
                    try {
                        reader(profile.getKey(), profile.getValue(), access.required("users").required(profile.getKey()).asText(),
                                corpus, home, full, action);
                    } catch (Exception error) {
                        throw new IllegalStateException("Fixture failed for " + profile.getKey(), error);
                    }
                }
                assertThat(db.queryForObject("SELECT count(*) FROM users", Integer.class)).isEqualTo(3);
                assertThat(db.queryForObject("SELECT count(*) FROM ai_usage_events", Integer.class)).isZero();
                assertThat(db.queryForObject("SELECT count(*) FROM domain_outbox", Integer.class)).isZero();
                assertThat(db.queryForObject("SELECT count(*) FROM book_chunks WHERE embedding IS NOT NULL",
                        Integer.class)).isZero();
            });
        }
    }

    private void reader(String username, JsonNode profile, String password, Corpus corpus,
                        Path home, boolean full, String action) throws Exception {
        boolean init = action.equals("init");
        if (init) db.update("INSERT INTO users(username,password_hash) VALUES (?,?)", username, passwords.encode(password));
        long user = db.queryForObject("SELECT id FROM users WHERE username=?", Long.class, username);
        assertThat(passwords.matches(password, db.queryForObject("SELECT password_hash FROM users WHERE id=?",
                String.class, user))).isTrue();
        var books = new ArrayList<Book>();
        int chunks = 0;
        for (var edition : corpus.books()) {
            if (!profile.required("books").has(edition.id()) || (!full && edition.split().equals("holdout"))) continue;
            Path file = home.resolve(edition.id() + ".epub");
            byte[] mapping = Files.readAllBytes(home.resolve(edition.id() + ".json"));
            assertThat(hash(mapping)).isEqualTo(edition.mapSha256());
            JsonNode position = json.readTree(mapping).required("positions").required(username);
            int percent = position.required("percent").asInt();
            assertThat(percent).isEqualTo(profile.required("books").required(edition.id()).asInt());
            String key = "books/" + user + "/" + edition.id() + ".epub";
            if (init || action.equals("restore")) {
                assertThat(hash(Files.readAllBytes(file))).isEqualTo(edition.sha256());
                storage.putObject(b -> b.bucket(bucket).key(key).contentType(MIME), RequestBody.fromFile(file));
            }
            try (var stream = storage.getObject(b -> b.bucket(bucket).key(key))) {
                var digest = MessageDigest.getInstance("SHA-256");
                stream.transferTo(new java.security.DigestOutputStream(java.io.OutputStream.nullOutputStream(), digest));
                assertThat(HexFormat.of().formatHex(digest.digest())).isEqualTo(edition.sha256());
            }
            Map<Integer, List<ParsedChunk>> chapters = Map.of();
            if (init) chapters = insertBook(user, edition, key, file, position, corpus.version());
            long id = db.queryForObject("""
                    SELECT b.id FROM books b JOIN reading_progress p ON p.book_id=b.id AND p.user_id=b.user_id
                    WHERE b.user_id=? AND b.file_hash=? AND b.object_key=? AND p.cfi=? AND p.spine_index=?
                      AND p.progress_percent=?
                    """, Long.class, user, edition.sha256(), key, position.required("cfi").asText(),
                    position.required("spine").asInt(), percent);
            int count = db.queryForObject("""
                    SELECT total_chunks FROM parse_jobs WHERE user_id=? AND book_id=? AND status='READY'
                      AND embedding_model=? AND total_chunks=(SELECT count(*) FROM book_chunks WHERE book_id=?)
                    """, Integer.class, user, id, LEXICAL, id);
            assertThat(count).isPositive();
            assertThat(db.queryForObject("""
                    SELECT EXISTS(SELECT FROM book_chunks WHERE book_id=? AND section_role='BODY'
                        AND (anchor_json->>'spineIndex')::int=?)
                    """, Boolean.class, id, position.required("spine").asInt()))
                    .as("No searchable body at %s progress", edition.id()).isTrue();
            chunks += count;
            // No history, memory or annotations are derived from blind titles.
            books.add(new Book(id, edition, position, chapters));
        }
        var visible = books.stream().filter(b -> b.edition().split().equals("dev")).toList();
        if (init && !visible.isEmpty()) seedActivity(user, profile, visible);
        var counts = db.queryForMap("""
                SELECT (SELECT count(*) FROM books WHERE user_id=u.id) AS books,
                    (SELECT count(*) FROM reading_notes WHERE user_id=u.id) AS notes,
                    (SELECT count(content) FROM reading_notes WHERE user_id=u.id) AS annotations,
                    (SELECT count(*) FROM reading_reflections WHERE user_id=u.id) AS reflections,
                    (SELECT count(*) FROM reader_memories WHERE user_id=u.id) AS memories,
                    (SELECT count(*) FROM chat_sessions WHERE user_id=u.id) AS sessions,
                    (SELECT count(*) FROM chat_messages WHERE user_id=u.id) AS messages
                FROM users u WHERE id=?
                """, user);
        assertThat(counts.get("books")).isEqualTo((long) books.size());
        assertThat(counts.get("messages")).isEqualTo(profile.required("sessions").asLong() * 2);
        for (String field : List.of("notes", "annotations", "reflections", "memories", "sessions")) {
            assertThat(counts.get(field)).isEqualTo(profile.required(field).asLong());
        }
        System.out.println(username + " " + counts + " lexicalChunks=" + chunks);
    }

    private Map<Integer, List<ParsedChunk>> insertBook(long user, Edition edition, String key, Path file, JsonNode pos,
                                            String version) throws Exception {
        var limits = new MultipartProperties();
        limits.setMaxFileSize(DataSize.ofMegabytes(200));
        var config = new EpubUploadConfig(limits);
        try (var stream = Files.newInputStream(file)) {
            var validated = new EpubFileValidator(config).validate(
                    new MockMultipartFile("file", edition.id() + ".epub", MIME, stream));
            assertThat(validated.fileHash()).isEqualTo(edition.sha256());
        }
        List<ParsedChunk> chunks = new EpubParserService(config).parse(Files.newInputStream(file));
        int percent = pos.required("percent").asInt();
        long id = db.queryForObject("""
                INSERT INTO books(user_id,title,original_filename,object_key,file_hash,file_size,reading_status)
                VALUES (?,?,?,?,?,?,?) RETURNING id
                """, Long.class, user, edition.title(), edition.title() + ".epub", key, edition.sha256(), edition.bytes(),
                percent == 100 ? "FINISHED" : "READING");
        db.update("""
                INSERT INTO reading_progress(user_id,book_id,cfi,spine_index,progress_percent,client_updated_at,updated_at)
                VALUES (?,?,?,?,?,now()-interval '72 hours',now()-interval '72 hours')
                """, user, id, pos.required("cfi").asText(), pos.required("spine").asInt(), percent);
        db.batchUpdate("""
                INSERT INTO book_chunks(user_id,book_id,chunk_index,chapter_title,anchor_json,content,section_role,embedding_model)
                VALUES (?,?,?,?,?::jsonb,?,?,?)
                """, chunks, 100, (ps, c) -> {
            ps.setLong(1, user);
            ps.setLong(2, id);
            ps.setInt(3, c.chunkIndex());
            ps.setString(4, c.chapterTitle());
            ps.setString(5, json.valueToTree(c.anchor()).toString());
            ps.setString(6, c.content());
            ps.setString(7, c.sectionRole().name());
            ps.setString(8, LEXICAL);
        });
        db.update("""
                INSERT INTO parse_jobs(user_id,book_id,status,total_chunks,embedding_model,pipeline_version,finished_at)
                VALUES (?,?,'READY',?,?,?,now())
                """, user, id, chunks.size(), LEXICAL, version);
        var chapters = chunks.stream().filter(c -> c.sectionRole().name().equals("BODY"))
                .collect(Collectors.groupingBy(c -> c.anchor().spineIndex()));
        assertThat(chapters).containsKey(pos.required("spine").asInt());
        return chapters;
    }

    private void seedActivity(long user, JsonNode profile, List<Book> books) {
        String marker = profile.required("marker").asText();
        String[] colors = {"YELLOW", "BLUE", "GREEN", "RED", "PURPLE", "GRAY"};
        var preferences = profile.required("preferences");
        for (int i = 0; i < profile.required("notes").asInt(); i++) {
            Book book = books.get(i % books.size());
            JsonNode anchor = book.position().required("notes").required(i / books.size());
            String quote = anchor.required("quote").asText();
            String chapter = book.chapters().get(anchor.required("spine").asInt()).stream()
                    .filter(c -> c.content().contains(quote)).findFirst().orElseThrow(
                            () -> new IllegalStateException("Unmatched highlight: " + book.edition().id())).chapterTitle();
            String comment = i < profile.required("annotations").asInt()
                    ? marker + "：" + preferences.required(i % books.size()).asText() + "（" + (i + 1) + "）" : null;
            db.update("""
                    INSERT INTO reading_notes(user_id,book_id,cfi,quote,content,color,chapter_title)
                    VALUES (?,?,?,?,?,?,?)
                    """, user, book.id(), anchor.required("cfi").asText(), quote,
                    comment, colors[(i + i / books.size()) % colors.length], chapter);
        }
        for (int i = 0; i < profile.required("reflections").asInt(); i++) {
            Book book = books.get(i % books.size());
            db.update("INSERT INTO reading_reflections(user_id,book_id,content) VALUES (?,?,?)",
                    user, book.id(), marker + "：重读《" + book.edition().title() + "》时核对第 "
                            + (i / books.size() + 1) + " 条划线。");
        }
        int sessions = profile.required("sessions").asInt();
        for (int i = 0; i < sessions; i++) {
            Book book = books.get(i % books.size());
            long session = db.queryForObject("""
                    INSERT INTO chat_sessions(user_id,book_id,title) VALUES (?,?,?) RETURNING id
                    """, Long.class, user, book.id(), "复读计划 " + (i + 1));
            var request = UUID.nameUUIDFromBytes((marker + ":" + i).getBytes(StandardCharsets.UTF_8));
            String focus = marker + "：《" + book.edition().title() + "》" + preferences.required(i).asText();
            db.update("""
                    INSERT INTO chat_messages(user_id,session_id,request_id,role,content,status)
                    VALUES (?,?,?,'USER',?,'COMPLETED'),(?,?,?,'ASSISTANT',?,'COMPLETED')
                    """, user, session, request, focus + "。下次复习时怎样核对？",
                    user, session, request, "按这个偏好核对书中依据，区分原意和个人理解。");
            for (int j = i; j < profile.required("memories").asInt(); j += sessions) {
                boolean question = j >= sessions;
                db.update("""
                        INSERT INTO reader_memories(user_id,memory_type,content,source_session_id,book_ids)
                        VALUES (?,?,?,?,ARRAY[?]::bigint[])
                        """, user, question ? "QUESTION" : "PREFERENCE_HINT",
                        focus + (question ? "。下次复习时怎样核对？" : "。"), session, book.id());
            }
        }
    }

    private static String hash(byte[] bytes) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }
}
