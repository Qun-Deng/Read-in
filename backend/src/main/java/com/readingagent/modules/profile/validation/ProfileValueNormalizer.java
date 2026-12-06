package com.readingagent.modules.profile.validation;

import java.util.Locale;

public final class ProfileValueNormalizer {
    private ProfileValueNormalizer() {
    }

    public static String display(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    public static String identity(String value) {
        return display(value).toLowerCase(Locale.ROOT);
    }
}
