package com.readingagent.modules.pipeline.embedding;

import com.readingagent.common.exception.BusinessException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.http.HttpTimeoutException;
import java.util.concurrent.CancellationException;
import java.util.regex.Pattern;
import org.springframework.ai.retry.NonTransientAiException;
import org.springframework.ai.retry.TransientAiException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

/** Applies only to embedding requests, never to book lookup, SQL or ranking failures. */
public final class EmbeddingFailures {
    private static final Pattern HTTP_STATUS = Pattern.compile("^HTTP (\\d{3})\\b");

    private EmbeddingFailures() {}

    public static boolean allowsLexicalFallback(RuntimeException failure) {
        if (Thread.currentThread().isInterrupted()) return false;
        if (failure instanceof EmbeddingCooldownException) return true;
        // LlmResilienceGuard translates an open embedding circuit to 503, not a budget 429.
        if (failure instanceof BusinessException business) return business.getCode() == 503;
        if (hasHardCause(failure)) return false;
        int status = providerStatus(failure);
        if (status != 0) {
            // Only the embedding endpoint's 404 starts the bounded cooldown. Business 404s above
            // (e.g. an inaccessible book) must never be reinterpreted as a provider outage.
            return status == 404 || status == 408 || status == 429
                    || status == 500 || status == 502 || status == 503 || status == 504;
        }
        if (failure instanceof TransientAiException) return true;
        if (failure instanceof ResourceAccessException access) {
            return access.contains(SocketTimeoutException.class) || access.contains(HttpTimeoutException.class)
                    || access.contains(ConnectException.class);
        }
        return false;
    }

    static boolean startsCooldown(RuntimeException failure) {
        return providerStatus(failure) == 404 && !hasHardCause(failure);
    }

    private static boolean hasHardCause(Throwable failure) {
        Throwable cause = failure.getCause();
        for (int depth = 0; cause != null && depth < 8; depth++, cause = cause.getCause()) {
            if (cause instanceof BusinessException || cause instanceof SecurityException
                    || cause instanceof CancellationException || cause instanceof InterruptedException
                    || cause instanceof IllegalArgumentException || cause instanceof IllegalStateException
                    || cause instanceof NonTransientAiException) return true;
            if (cause instanceof RestClientResponseException http && http.getStatusCode().is4xxClientError()
                    && http.getStatusCode().value() != 408 && http.getStatusCode().value() != 429) return true;
        }
        return false;
    }

    private static int providerStatus(RuntimeException failure) {
        if (failure instanceof RestClientResponseException response) return response.getStatusCode().value();
        // Spring AI exposes the HTTP status only in the leading part of its error message.
        if (failure instanceof NonTransientAiException || failure instanceof TransientAiException
                || failure.getClass() == RuntimeException.class) {
            var match = HTTP_STATUS.matcher(String.valueOf(failure.getMessage()));
            if (match.find()) return Integer.parseInt(match.group(1));
        }
        return 0;
    }
}
