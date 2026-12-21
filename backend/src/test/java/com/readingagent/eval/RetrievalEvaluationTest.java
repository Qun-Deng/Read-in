package com.readingagent.eval;

import com.readingagent.common.security.UserContext;
import com.readingagent.eval.EvalDataset.Book;
import com.readingagent.eval.EvalDataset.Question;
import com.readingagent.eval.EvalDataset.Ref;
import com.readingagent.eval.RetrievalReport.QuestionResult;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import com.readingagent.modules.cache.QueryEmbeddingCache;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.retrieval.service.LexicalSearchCapability;
import com.readingagent.modules.retrieval.service.PgroongaQuerySanitizer;
import com.readingagent.modules.pipeline.embedding.SpringAiEmbeddingClient;
import com.readingagent.modules.pipeline.indexing.ChunkIndexWriter;
import com.readingagent.modules.pipeline.indexing.IndexedChunk;
import com.readingagent.modules.pipeline.job.mapper.ParseJobMapper;
import com.readingagent.modules.pipeline.parser.EpubParserService;
import com.readingagent.modules.pipeline.parser.ParsedChunk;
import com.readingagent.modules.rag.service.RagRetrievalService;
import com.readingagent.modules.retrieval.service.LibraryPassageRetrievalService;
import com.readingagent.testsupport.PostgresTestContainers;
import io.jsonwebtoken.Jwts;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.IntFunction;
import javax.crypto.SecretKey;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Retrieval evaluation over the real parser, index writer and retrieval services.
 * Not part of the normal build: run with {@code ./mvnw test -Peval} (see the root README.md).
 */
@Tag("eval")
@SpringBootTest
@Testcontainers
class RetrievalEvaluationTest {
    static final int MAX_K = 10;
    private static final SecretKey JWT_KEY = Jwts.SIG.HS256.key().build();

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = Boolean.getBoolean("eval.pgroonga")
            ? PostgresTestContainers.pgVectorGroonga()
            : PostgresTestContainers.pgVector();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("jwt.secret", () -> Base64.getEncoder().encodeToString(JWT_KEY.getEncoded()));
    }

    @TestConfiguration
    static class EvalConfig {
        @Bean
        @Primary
        EmbeddingClient evalEmbeddingClient(ObjectProvider<SpringAiEmbeddingClient> production,
                                            @Value("${eval.embeddings:openai}") String mode,
                                            @Value("${pipeline.embedding.expected-dimensions}") int dimensions) {
            if ("hash".equals(mode)) {
                return new EvalEmbeddingClients.Hashing(dimensions);
            }
            if (blank(System.getenv("EMBEDDING_BASE_URL")) && blank(System.getenv("OPENAI_API_KEY"))) {
                throw new IllegalStateException("No embedding endpoint: set EMBEDDING_BASE_URL (a local server, "
                        + "see the root README.md) or OPENAI_API_KEY, or pass -Deval.embeddings=hash for an offline "
                        + "smoke run.");
            }
            return new EvalEmbeddingClients.Caching(production.getObject(), evalRoot().resolve(".cache/embeddings"));
        }
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired EpubParserService parser;
    @Autowired ChunkIndexWriter indexWriter;
    @Autowired ParseJobMapper jobMapper;
    @Autowired EmbeddingClient embeddings;
    @Autowired RagRetrievalService bookRetrieval;
    @Autowired LibraryPassageRetrievalService libraryRetrieval;
    @Autowired BookChunkMapper chunks;
    @Autowired QueryEmbeddingCache queries;
    @Autowired LexicalSearchCapability lexical;
    @Value("${pipeline.embedding.pipeline-version}") String pipelineVersion;
    @Value("${pipeline.embedding.batch-size}") int embeddingBatch;

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void evaluateRetrieval() throws Exception {
        boolean ablation = Boolean.getBoolean("eval.ablation");
        if (ablation && !lexical.isPgroongaAvailable()) {
            throw new IllegalStateException("Ablation requires -Deval.pgroonga=true");
        }
        EvalDataset dataset = EvalDataset.load(evalRoot());
        dataset.verifyBooks();
        Long userId = jdbc.queryForObject("INSERT INTO users (username, password_hash) VALUES (?, ?) RETURNING id",
                Long.class, "eval_" + UUID.randomUUID().toString().substring(0, 8), "eval-hash");

        Map<String, Long> bookIds = new LinkedHashMap<>();
        Map<Long, String> bookNames = new LinkedHashMap<>();
        Map<String, List<IndexedText>> corpus = new LinkedHashMap<>();
        List<RetrievalReport.BookStats> stats = new ArrayList<>();
        for (Book book : dataset.books()) {
            Long bookId = index(userId, book, dataset.bookFile(book));
            bookIds.put(book.id(), bookId);
            bookNames.put(bookId, book.id());
            List<IndexedText> chunks = jdbc.query(
                    "SELECT chunk_index, content FROM book_chunks WHERE book_id = ? ORDER BY chunk_index",
                    (row, i) -> new IndexedText(row.getInt(1), EvalDataset.normalize(row.getString(2)),
                            row.getString(2).length()), bookId);
            corpus.put(book.id(), chunks);
            stats.add(new RetrievalReport.BookStats(book.id(), chunks.size(),
                    chunks.stream().mapToInt(IndexedText::chars).sum()));
        }
        verifyQuotes(dataset, corpus);

        UserContext.setUserId(userId);
        if (ablation) {
            compare(dataset, stats, bookIds, bookNames, corpus);
            return;
        }
        List<QuestionResult> results = new ArrayList<>();
        for (Question question : dataset.questions()) {
            results.add(evaluate(question, bookIds, bookNames, corpus));
        }

        RetrievalReport report = new RetrievalReport(System.getProperty("eval.label", "unlabelled"),
                embeddings.modelName(), pipelineVersion, stats, results);
        Path written = report.write(evalRoot().resolve("results"));
        System.out.println(report.markdown());
        System.out.println("Report written to " + written);
        if (embeddings instanceof EvalEmbeddingClients.Caching caching) {
            System.out.println("Embedding cache misses this run: " + caching.misses());
        }
    }

    private enum Arm { VECTOR, TRGM, PHRASE, BIGRAM, LEXICAL, LEXICAL_BIGRAM }

    // Work on one immutable index and one query embedding. Rotate the first arm by
    // question so that one method does not always pay for the first access.
    private void compare(EvalDataset dataset, List<RetrievalReport.BookStats> stats,
                         Map<String, Long> bookIds, Map<Long, String> bookNames,
                         Map<String, List<IndexedText>> corpus) throws Exception {
        Map<String, List<QuestionResult>> results = new LinkedHashMap<>();
        List<Arm> arms = List.of(Arm.values());
        for (Arm arm : arms) results.put(arm.name(), new ArrayList<>());
        int start = 0;
        for (Question q : dataset.questions()) {
            String vector = queries.embedQueryVectorJson(embeddings, q.question());
            Integer bound = upperBound(q, corpus);
            for (int i = 0; i < arms.size(); i++) {
                Arm arm = arms.get((i + start) % arms.size());
                String query = switch (arm) {
                    case VECTOR, TRGM -> "";
                    case PHRASE, LEXICAL -> PgroongaQuerySanitizer.toQuery(q.question());
                    case BIGRAM, LEXICAL_BIGRAM -> PgroongaQuerySanitizer.expandedPassageQuery(q.question());
                };
                results.get(arm.name()).add(score(q, k -> candidates(arm, q, k, bound, vector, query, bookIds, bookNames)));
            }
            start++;
        }
        var reports = new ArrayList<RetrievalReport>();
        results.forEach((arm, rows) -> reports.add(new RetrievalReport(arm, embeddings.modelName(), pipelineVersion,
                stats, rows)));
        Path dir = Path.of("target", "retrieval-eval", System.getProperty("eval.label", "ablation")
                .replaceAll("[^A-Za-z0-9_-]", "_"));
        for (var report : reports) report.write(dir);
        RetrievalComparison.write(dir, reports, embeddings.queryInstruction());
        System.out.println("Report written to " + dir);
    }

    private List<Retrieved> candidates(Arm arm, Question q, int k, Integer bound, String vector, String lexicalQuery,
                                       Map<String, Long> bookIds, Map<Long, String> bookNames) {
        Long user = UserContext.getUserId();
        String model = embeddings.modelName();
        if (arm == Arm.LEXICAL || arm == Arm.LEXICAL_BIGRAM) {
            if (q.libraryScope()) {
                return chunks.retrieveCrossBookPgroongaLexical(user, null, q.question(), lexicalQuery, k).stream()
                        .map(r -> new Retrieved(bookNames.get(r.bookId()), r.content())).toList();
            }
            Long book = bookIds.get(q.book());
            var hits = chunks.retrievePgroongaLexical(user, book, q.question(), lexicalQuery, k, bound);
            if (hits.isEmpty()) hits = chunks.retrieveLexical(user, book, q.question(), k, bound);
            return hits.stream().map(r -> new Retrieved(bookNames.get(r.getBookId()), r.getContent())).toList();
        }
        // In the PGroonga mapper an empty lexical query disables lex_hits (including
        // its literal boost). The pure vector arm therefore keeps identical neighbours.
        if (q.libraryScope()) {
            var hits = arm == Arm.TRGM
                    ? chunks.retrieveCrossBook(user, null, q.question(), vector, model, k)
                    : chunks.retrieveCrossBookPgroonga(user, null, q.question(), lexicalQuery, vector, model, k);
            return hits.stream().map(r -> new Retrieved(bookNames.get(r.bookId()), r.content())).toList();
        }
        Long book = bookIds.get(q.book());
        var hits = arm == Arm.TRGM
                ? chunks.retrieve(user, book, q.question(), vector, model, k, bound)
                : chunks.retrievePgroonga(user, book, q.question(), lexicalQuery, vector, model, k, bound);
        return hits.stream().map(r -> new Retrieved(bookNames.get(r.getBookId()), r.getContent())).toList();
    }

    private Long index(Long userId, Book book, Path file) throws Exception {
        Long bookId = jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, ?, ?, ?, ?, ?) RETURNING id
                """, Long.class, userId, book.title(), book.file(), "eval/" + userId + "/" + book.id(),
                book.sha256(), Files.size(file));
        Long jobId = jdbc.queryForObject("""
                INSERT INTO parse_jobs (user_id, book_id, status) VALUES (?, ?, 'INDEXING') RETURNING id
                """, Long.class, userId, bookId);

        List<ParsedChunk> parsed;
        try (var input = Files.newInputStream(file)) {
            parsed = parser.parse(input);
        }
        List<IndexedChunk> indexed = new ArrayList<>(parsed.size());
        for (int start = 0; start < parsed.size(); start += embeddingBatch) {
            List<ParsedChunk> batch = parsed.subList(start, Math.min(start + embeddingBatch, parsed.size()));
            List<float[]> vectors = embeddings.embed(
                    batch.stream().map(chunk -> chunk.embeddingText(book.title())).toList());
            for (int i = 0; i < batch.size(); i++) {
                indexed.add(new IndexedChunk(batch.get(i), vectors.get(i)));
            }
        }
        indexWriter.replaceChunks(jobMapper.selectById(jobId), indexed, embeddings.modelName(), pipelineVersion);
        return bookId;
    }

    /** Every quote must sit inside one chunk; otherwise the metrics would silently undercount. */
    private void verifyQuotes(EvalDataset dataset, Map<String, List<IndexedText>> corpus) {
        List<String> problems = new ArrayList<>();
        for (Question question : dataset.questions()) {
            List<Ref> refs = new ArrayList<>(question.gold());
            refs.addAll(question.forbidden());
            if (question.readUpTo() != null) {
                refs.add(question.readUpTo());
            }
            for (Ref ref : refs) {
                List<IndexedText> chunks = corpus.get(ref.book());
                if (chunks == null) {
                    problems.add(question.id() + ": unknown book " + ref.book());
                } else if (chunks.stream().noneMatch(chunk -> chunk.contains(ref.quote()))) {
                    problems.add(question.id() + ": no single chunk of " + ref.book() + " contains \"" + ref.quote() + "\"");
                }
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Evaluation labels do not match the parsed books:\n  "
                    + String.join("\n  ", problems));
        }
    }

    private static Integer upperBound(Question question, Map<String, List<IndexedText>> corpus) {
        return question.bounded() ? lastChunkContaining(corpus.get(question.readUpTo().book()),
                question.readUpTo().quote()) : null;
    }

    private QuestionResult evaluate(Question question, Map<String, Long> bookIds, Map<Long, String> bookNames,
                                    Map<String, List<IndexedText>> corpus) {
        Integer bound = upperBound(question, corpus);
        return score(question, k -> retrieve(question, k, bound, bookIds, bookNames));
    }

    private static QuestionResult score(Question question, IntFunction<List<Retrieved>> search) {
        int firstHit = 0;
        double recallAt5 = 0;
        double recallAt10 = 0;
        boolean leakAt5 = false;
        boolean leakAt10 = false;
        int contextCharsAt5 = 0;
        long microsAt5 = 0;
        for (int k = 1; k <= MAX_K; k++) {
            long start = System.nanoTime();
            List<Retrieved> retrieved = search.apply(k);
            if (k == 5) microsAt5 = (System.nanoTime() - start) / 1_000;
            Set<Ref> found = new HashSet<>();
            for (Ref gold : question.gold()) {
                if (retrieved.stream().anyMatch(r -> r.book().equals(gold.book()) && r.contains(gold.quote()))) {
                    found.add(gold);
                }
            }
            boolean leaked = question.forbidden().stream().anyMatch(forbidden -> retrieved.stream()
                    .anyMatch(r -> r.book().equals(forbidden.book()) && r.contains(forbidden.quote())));
            if (firstHit == 0 && !found.isEmpty()) {
                firstHit = k;
            }
            double recall = question.gold().isEmpty() ? 0 : (double) found.size() / question.gold().size();
            if (k == 5) {
                recallAt5 = recall;
                leakAt5 = leaked;
                contextCharsAt5 = retrieved.stream().mapToInt(Retrieved::chars).sum();
            }
            if (k == MAX_K) {
                recallAt10 = recall;
                leakAt10 = leaked;
            }
        }
        return new QuestionResult(question.id(), question.type(), question.scope(), question.gold().size(),
                firstHit, recallAt5, recallAt10, question.bounded(), question.forbidden().size(),
                leakAt5, leakAt10, contextCharsAt5, microsAt5);
    }

    private List<Retrieved> retrieve(Question question, int k, Integer maxChunkIndex,
                                     Map<String, Long> bookIds, Map<Long, String> bookNames) {
        if (question.libraryScope()) {
            return libraryRetrieval.search(question.question(), null, k).stream()
                    .map(r -> new Retrieved(bookNames.get(r.bookId()), r.content()))
                    .toList();
        }
        return bookRetrieval.retrieve(bookIds.get(question.book()), question.question(), k, maxChunkIndex).stream()
                .map(r -> new Retrieved(bookNames.get(r.bookId()), r.content()))
                .toList();
    }

    private static Integer lastChunkContaining(List<IndexedText> chunks, String quote) {
        return chunks.stream().filter(chunk -> chunk.contains(quote))
                .mapToInt(IndexedText::chunkIndex).max().orElseThrow();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    static Path evalRoot() {
        return Path.of(System.getProperty("eval.root", "../eval")).toAbsolutePath().normalize();
    }

    private record IndexedText(int chunkIndex, String normalized, int chars) {
        boolean contains(String quote) {
            return normalized.contains(EvalDataset.normalize(quote));
        }
    }

    private record Retrieved(String book, String content) {
        boolean contains(String quote) {
            return EvalDataset.normalize(content).contains(EvalDataset.normalize(quote));
        }

        int chars() {
            return content.length();
        }
    }
}
