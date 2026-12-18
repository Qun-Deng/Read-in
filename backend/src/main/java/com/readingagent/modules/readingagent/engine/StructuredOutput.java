package com.readingagent.modules.readingagent.engine;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Set;

/** One complete object, optionally inside one Markdown fence. Never salvage trailing prose. */
final class StructuredOutput {
    static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    static JsonNode object(String raw, int limit, String... allowed) {
        if (raw == null || raw.length() > limit) throw new IllegalArgumentException("Invalid output size");
        String text = raw.strip();
        if (text.startsWith("```") && text.endsWith("```") && text.length() >= 6) {
            text = text.substring(3, text.length() - 3).replaceFirst("(?i)^json\\s*", "").strip();
        }
        try {
            return fields(JSON.readTree(text), allowed);
        } catch (JsonProcessingException malformed) {
            throw new IllegalArgumentException("Malformed structured response");
        }
    }

    static JsonNode fields(JsonNode object, String... allowed) {
        var keys = Set.of(allowed);
        if (object == null || !object.isObject() || object.properties().stream().anyMatch(e -> !keys.contains(e.getKey()))) {
            throw new IllegalArgumentException("Invalid response fields");
        }
        return object;
    }

    static String text(JsonNode item, String field, int limit) {
        String value = item.path(field).textValue();
        if (value == null || value.isBlank() || value.length() > limit || value.chars().anyMatch(Character::isISOControl)
                || value.contains("<") || value.contains(">")) throw new IllegalArgumentException("Invalid text");
        return value.strip();
    }

    static String encode(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize reading data", ex);
        }
    }
}
