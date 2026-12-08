package com.readingagent.eval;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The retrieval evaluation set: the book manifest (eval/books.json) and the questions
 * (eval/retrieval/questions.jsonl). Answers are marked by short exact quotes, not chunk ids,
 * so the same labels survive any change to parsing or chunking.
 */
record EvalDataset(Path root, List<Book> books, List<Question> questions) {
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final ObjectMapper JSON = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    record Book(String id, String file, String title, String edition, String sha256) {
    }

    record Manifest(List<Book> books) {
    }

    record Ref(String book, String quote) {
    }

    /** scope is "book" (one book, optionally bounded by readUpTo) or "library" (every book). */
    record Question(String id, String scope, String book, String type, String question,
                    List<Ref> gold, Ref readUpTo, List<Ref> forbidden) {
        Question {
            gold = gold == null ? List.of() : List.copyOf(gold);
            forbidden = forbidden == null ? List.of() : List.copyOf(forbidden);
        }

        boolean libraryScope() {
            return "library".equals(scope);
        }

        boolean bounded() {
            return readUpTo != null;
        }
    }

    static EvalDataset load(Path root) throws IOException {
        Manifest manifest = JSON.readValue(root.resolve("books.json").toFile(), Manifest.class);
        List<Question> questions = new ArrayList<>();
        for (String line : Files.readAllLines(root.resolve("retrieval/questions.jsonl"))) {
            if (!line.isBlank()) {
                questions.add(JSON.readValue(line, Question.class));
            }
        }
        return new EvalDataset(root, List.copyOf(manifest.books()), List.copyOf(questions));
    }

    Path bookFile(Book book) {
        return root.resolve("books").resolve(book.file());
    }

    /** Fails with a readable message when a book is missing or is not the edition the labels were written for. */
    void verifyBooks() throws IOException {
        List<String> problems = new ArrayList<>();
        for (Book book : books) {
            Path file = bookFile(book);
            if (!Files.isRegularFile(file)) {
                problems.add("missing " + file + " (" + book.title() + ", " + book.edition() + ")");
            } else if (!sha256(file).equals(book.sha256())) {
                problems.add("different edition: " + file + " does not match books.json sha256");
            }
        }
        if (!problems.isEmpty()) {
            throw new IllegalStateException("Evaluation books are not in place:\n  " + String.join("\n  ", problems));
        }
    }

    /** Quotes and chunk text are compared after NFKC normalization with all whitespace removed. */
    static String normalize(String text) {
        return WHITESPACE.matcher(Normalizer.normalize(text, Normalizer.Form.NFKC)).replaceAll("");
    }

    private static String sha256(Path file) throws IOException {
        try (DigestInputStream input = new DigestInputStream(Files.newInputStream(file),
                MessageDigest.getInstance("SHA-256"))) {
            input.transferTo(OutputStream.nullOutputStream());
            return HexFormat.of().formatHex(input.getMessageDigest().digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(exception);
        }
    }
}
