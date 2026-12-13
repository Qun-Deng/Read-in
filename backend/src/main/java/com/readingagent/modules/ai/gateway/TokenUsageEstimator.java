package com.readingagent.modules.ai.gateway;

import java.util.List;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Extracts actual token usage from provider metadata or falls back to a deterministic
 * CJK-aware token estimator. Never fabricates zero tokens when usage is missing.
 */
public final class TokenUsageEstimator {

    public enum UsageSource {
        ACTUAL,
        ESTIMATED,
        UNKNOWN
    }

    public record TokenUsage(
            Integer promptTokens,
            Integer completionTokens,
            Integer totalTokens,
            UsageSource source) {

        public static TokenUsage unknown() {
            return new TokenUsage(null, null, null, UsageSource.UNKNOWN);
        }
    }

    private TokenUsageEstimator() {
    }

    public static TokenUsage resolveChat(Usage providerUsage, Prompt prompt, String completionText) {
        TokenUsage actual = fromProviderUsage(providerUsage);
        if (actual != null) {
            return actual;
        }
        int promptEst = estimatePromptTokens(prompt);
        int completionEst = estimateTextTokens(completionText);
        if (promptEst == 0 && completionEst == 0) {
            return TokenUsage.unknown();
        }
        return new TokenUsage(promptEst, completionEst, promptEst + completionEst, UsageSource.ESTIMATED);
    }

    public static TokenUsage resolveEmbedding(Usage providerUsage, List<String> texts) {
        TokenUsage actual = fromProviderUsage(providerUsage);
        if (actual != null) {
            int prompt = actual.promptTokens() != null ? actual.promptTokens()
                    : (actual.totalTokens() != null ? actual.totalTokens() : 0);
            int total = actual.totalTokens() != null ? actual.totalTokens() : prompt;
            return new TokenUsage(prompt, 0, total, UsageSource.ACTUAL);
        }
        if (texts == null || texts.isEmpty()) {
            return TokenUsage.unknown();
        }
        int promptEst = 0;
        for (String text : texts) {
            promptEst += estimateTextTokens(text);
        }
        if (promptEst == 0) {
            return TokenUsage.unknown();
        }
        return new TokenUsage(promptEst, 0, promptEst, UsageSource.ESTIMATED);
    }

    static TokenUsage fromProviderUsage(Usage usage) {
        if (usage == null) {
            return null;
        }
        Integer prompt = sanitizeCount(usage.getPromptTokens());
        Integer completion = sanitizeCount(usage.getCompletionTokens());
        Integer total = sanitizeCount(usage.getTotalTokens());

        boolean hasPrompt = prompt != null && prompt > 0;
        boolean hasCompletion = completion != null && completion > 0;
        boolean hasTotal = total != null && total > 0;
        if (!hasPrompt && !hasCompletion && !hasTotal) {
            return null;
        }
        int resolvedPrompt = prompt == null ? 0 : prompt;
        int resolvedCompletion = completion == null ? 0 : completion;
        int resolvedTotal = hasTotal ? total : (resolvedPrompt + resolvedCompletion);
        return new TokenUsage(resolvedPrompt, resolvedCompletion, resolvedTotal, UsageSource.ACTUAL);
    }

    public static int estimatePromptTokens(Prompt prompt) {
        if (prompt == null || prompt.getInstructions() == null || prompt.getInstructions().isEmpty()) {
            return 0;
        }
        int total = 0;
        for (Message message : prompt.getInstructions()) {
            if (message == null) {
                continue;
            }
            int msgTokens = estimateTextTokens(message.getText());
            if (msgTokens > 0) {
                // Small per-message framing overhead.
                total += msgTokens + 4;
            }
        }
        return total;
    }

    public static int estimateTextTokens(String text) {
        if (text == null || text.isBlank()) {
            return 0;
        }
        double estimated = 0.0;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (isCjk(ch)) {
                estimated += 0.70;
            } else if (Character.isWhitespace(ch)) {
                estimated += 0.10;
            } else {
                estimated += 0.25;
            }
        }
        return Math.max(1, (int) Math.ceil(estimated));
    }

    private static boolean isCjk(char ch) {
        Character.UnicodeBlock block = Character.UnicodeBlock.of(ch);
        return block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_A
                || block == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS_EXTENSION_B
                || block == Character.UnicodeBlock.CJK_COMPATIBILITY_IDEOGRAPHS
                || block == Character.UnicodeBlock.CJK_SYMBOLS_AND_PUNCTUATION
                || block == Character.UnicodeBlock.HALFWIDTH_AND_FULLWIDTH_FORMS
                || block == Character.UnicodeBlock.HIRAGANA
                || block == Character.UnicodeBlock.KATAKANA
                || block == Character.UnicodeBlock.HANGUL_SYLLABLES;
    }

    private static Integer sanitizeCount(Integer raw) {
        return (raw == null || raw < 0) ? null : raw;
    }
}
