package com.readingagent.testsupport;

import java.nio.file.Files;
import java.nio.file.Path;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.images.builder.ImageFromDockerfile;
import org.testcontainers.utility.DockerImageName;

/**
 * Shared PostgreSQL Testcontainers factories supporting both stock pgvector and PGroonga-enabled images.
 */
public final class PostgresTestContainers {
    private static final String DEFAULT_PGVECTOR_IMAGE = "pgvector/pgvector:pg17";

    private PostgresTestContainers() {
    }

    /**
     * Creates a PostgreSQL 17 container with both {@code pgvector} and {@code pgroonga} installed.
     * Uses {@code TEST_POSTGRES_PGROONGA_IMAGE} when provided (e.g., pre-built in CI), otherwise
     * builds from {@code infra/postgres/Dockerfile}.
     */
    public static PostgreSQLContainer<?> pgVectorGroonga() {
        String prebuilt = System.getenv("TEST_POSTGRES_PGROONGA_IMAGE");
        if (prebuilt != null && !prebuilt.isBlank()) {
            return new PostgreSQLContainer<>(
                    DockerImageName.parse(prebuilt).asCompatibleSubstituteFor("postgres"));
        }
        Path dockerfile = resolvePostgresDockerfile();
        ImageFromDockerfile image = new ImageFromDockerfile("readin-test-pg17-pgroonga", false)
                .withDockerfile(dockerfile);
        return new PostgreSQLContainer<>(
                DockerImageName.parse(image.get()).asCompatibleSubstituteFor("postgres"));
    }

    public static PostgreSQLContainer<?> pgVector() {
        return new PostgreSQLContainer<>(DEFAULT_PGVECTOR_IMAGE);
    }

    private static Path resolvePostgresDockerfile() {
        Path fromBackend = Path.of("../infra/postgres/Dockerfile").toAbsolutePath().normalize();
        if (Files.isRegularFile(fromBackend)) {
            return fromBackend;
        }
        Path fromRoot = Path.of("infra/postgres/Dockerfile").toAbsolutePath().normalize();
        if (Files.isRegularFile(fromRoot)) {
            return fromRoot;
        }
        throw new IllegalStateException("Unable to locate infra/postgres/Dockerfile");
    }
}
