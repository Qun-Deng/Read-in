package com.readingagent.common.result;

import java.util.List;
import java.util.Objects;

public record PageResult<T>(
        List<T> records,
        int page,
        int size,
        long total,
        long pages) {

    public PageResult {
        Objects.requireNonNull(records, "records");
        records = List.copyOf(records);
    }
}
