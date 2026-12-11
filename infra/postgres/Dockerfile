# PostgreSQL 17 (Debian Bookworm) with pgvector and PGroonga (CJK-native full-text search).
FROM pgvector/pgvector:pg17-bookworm

ENV DEBIAN_FRONTEND=noninteractive

RUN set -eux; \
    apt_opts="-o Acquire::Retries=5 -o Acquire::http::Pipeline-Depth=0 -o Acquire::BrokenProxy=true"; \
    retry() { \
        for i in 1 2 3 4 5 6 7 8 9 10; do \
            if "$@"; then return 0; fi; \
            sleep 2; \
        done; \
        return 1; \
    }; \
    retry apt-get $apt_opts update; \
    retry apt-get $apt_opts install -y --no-install-recommends ca-certificates wget; \
    [ -f /etc/apt/sources.list.d/debian.sources ] && sed -i 's|http://deb.debian.org|https://deb.debian.org|g' /etc/apt/sources.list.d/debian.sources; \
    [ -f /etc/apt/sources.list.d/pgdg.list ] && sed -i 's|http://apt.postgresql.org|https://apt.postgresql.org|g' /etc/apt/sources.list.d/pgdg.list; \
    retry wget -q --tries=5 https://packages.groonga.org/debian/groonga-apt-source-latest-bookworm.deb; \
    retry apt-get $apt_opts install -y --no-install-recommends ./groonga-apt-source-latest-bookworm.deb; \
    rm -f groonga-apt-source-latest-bookworm.deb; \
    retry apt-get $apt_opts update; \
    retry apt-get $apt_opts install -y --no-install-recommends postgresql-17-pgdg-pgroonga; \
    apt-get purge -y --auto-remove wget; \
    rm -rf /var/lib/apt/lists/*
