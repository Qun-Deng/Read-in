package com.readingagent.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.pipeline.embedding.EmbeddingClient;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/** Embedding clients used only by the evaluation. */
final class EvalEmbeddingClients {
    private EvalEmbeddingClients() {
    }

    /**
     * Wraps the production client with an on-disk cache keyed by model and text hash,
     * so re-running the evaluation after a retrieval change costs nothing and is deterministic.
     */
    static final class Caching implements EmbeddingClient {
        private static final ObjectMapper JSON = new ObjectMapper();

        private final EmbeddingClient delegate;
        private final Path file;
        private final Map<String, float[]> cache = new HashMap<>();
        private int misses;

        Caching(EmbeddingClient delegate, Path cacheDirectory) {
            this.delegate = delegate;
            this.file = cacheDirectory.resolve(delegate.modelName().replaceAll("[^A-Za-z0-9._-]", "_") + ".jsonl");
            try {
                Files.createDirectories(cacheDirectory);
                if (Files.exists(file)) {
                    for (String line : Files.readAllLines(file)) {
                        Entry entry = JSON.readValue(line, Entry.class);
                        cache.put(entry.key(), entry.vector());
                    }
                }
            } catch (IOException exception) {
                throw new UncheckedIOException(exception);
            }
        }

        record Entry(String key, float[] vector) {
        }

        @Override
        public synchronized List<float[]> embed(List<String> texts) {
            List<String> missing = new ArrayList<>();
            for (String text : texts) {
                if (!cache.containsKey(key(text)) && !missing.contains(text)) {
                    missing.add(text);
                }
            }
            if (!missing.isEmpty()) {
                List<float[]> vectors = delegate.embed(missing);
                if (vectors.size() != missing.size()) {
                    throw new IllegalStateException("Embedding response count does not match request");
                }
                misses += missing.size();
                try (BufferedWriter out = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                        StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                    for (int i = 0; i < missing.size(); i++) {
                        String key = key(missing.get(i));
                        cache.put(key, vectors.get(i));
                        out.write(JSON.writeValueAsString(new Entry(key, vectors.get(i))));
                        out.newLine();
                    }
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
            }
            return texts.stream().map(text -> cache.get(key(text))).toList();
        }

        int misses() {
            return misses;
        }

        @Override
        public String modelName() {
            return delegate.modelName();
        }

        @Override
        public int dimensions() {
            return delegate.dimensions();
        }

        @Override
        public String queryInstruction() {
            return delegate.queryInstruction();
        }

        private String key(String text) {
            try {
                byte[] digest = MessageDigest.getInstance("SHA-256")
                        .digest((delegate.modelName() + "\n" + text).getBytes(StandardCharsets.UTF_8));
                return HexFormat.of().formatHex(digest);
            } catch (NoSuchAlgorithmException exception) {
                throw new IllegalStateException(exception);
            }
        }
    }

    /**
     * A deterministic, offline stand-in: hashed character unigrams and bigrams, L2-normalized.
     * It is a lexical baseline for running the harness without an API key; its numbers are not
     * the production model's and are labelled with this model name in every report.
     */
    static final class Hashing implements EmbeddingClient {
        static final String MODEL = "local-hash-ngram-v1";
        private final int dimensions;

        Hashing(int dimensions) {
            this.dimensions = dimensions;
        }

        @Override
        public List<float[]> embed(List<String> texts) {
            return texts.stream().map(this::embedOne).toList();
        }

        private float[] embedOne(String text) {
            float[] vector = new float[dimensions];
            int[] codePoints = EvalDataset.normalize(text).codePoints().toArray();
            for (int i = 0; i < codePoints.length; i++) {
                add(vector, "1:" + codePoints[i], 1f);
                if (i + 1 < codePoints.length) {
                    add(vector, "2:" + codePoints[i] + ":" + codePoints[i + 1], 1.5f);
                }
            }
            double norm = 0;
            for (float value : vector) {
                norm += value * value;
            }
            if (norm == 0) {
                vector[0] = 1;
                return vector;
            }
            float scale = (float) (1 / Math.sqrt(norm));
            for (int i = 0; i < vector.length; i++) {
                vector[i] *= scale;
            }
            return vector;
        }

        private void add(float[] vector, String feature, float weight) {
            int hash = feature.hashCode() * 0x9E3779B1;
            int index = Math.floorMod(hash, dimensions);
            vector[index] += (hash >>> 31) == 0 ? weight : -weight;
        }

        @Override
        public String modelName() {
            return MODEL;
        }

        @Override
        public int dimensions() {
            return dimensions;
        }
    }
}
