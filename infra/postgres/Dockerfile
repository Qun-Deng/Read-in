# PostgreSQL 17 with pgvector and PGroonga (CJK-native full-text search without tokenizer tuning).
FROM pgvector/pgvector:pg17

ENV DEBIAN_FRONTEND=noninteractive

RUN apt-get update && apt-get install -y --no-install-recommends \
    ca-certificates \
    gnupg \
    lsb-release \
    postgresql-common \
    wget \
    && rm -rf /var/lib/apt/lists/*

RUN bash /usr/share/postgresql-common/pgdg/apt.postgresql.org.sh -y \
    && wget -q https://packages.groonga.org/debian/groonga-apt-source-latest-bookworm.deb \
    && apt-get install -y --no-install-recommends ./groonga-apt-source-latest-bookworm.deb \
    && rm -f groonga-apt-source-latest-bookworm.deb \
    && apt-get update \
    && apt-get install -y --no-install-recommends postgresql-17-pgdg-pgroonga \
    && rm -rf /var/lib/apt/lists/*
