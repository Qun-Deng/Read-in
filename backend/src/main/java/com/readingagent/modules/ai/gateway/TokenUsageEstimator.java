package com.readingagent.modules.ai.gateway;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingType;
import java.util.List;
import java.util.Locale;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;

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

        boolean completeReceipt() {
            return source == UsageSource.ACTUAL && promptTokens != null && promptTokens > 0
                    && completionTokens != null && completionTokens >= 0 && totalTokens != null
                    && totalTokens == (long) promptTokens + completionTokens;
        }
    }

    private TokenUsageEstimator() {
    }

    // No matching local DeepSeek tokenizer: do not present OpenAI BPE counts as provider usage.
    enum Estimator {
        O200K_BASE, CJK_HEURISTIC;

        static Estimator forModel(String model) {
            String key = model == null ? "" : model.trim().toLowerCase(Locale.ROOT);
            // Restrict OpenAI's tiktoken/model.py mapping to supported chat families and snapshots.
            return key.matches("gpt-(4o(-mini)?|4\\.1(-mini|-nano)?)(-\\d{4}-\\d{2}-\\d{2})?")
                    ? O200K_BASE : CJK_HEURISTIC;
        }

        int count(String text) {
            if (text == null || text.isEmpty()) return 0;
            return this == O200K_BASE ? OpenAiEncoding.VALUE.countTokensOrdinary(text) : estimateTextTokens(text);
        }
    }

    private static final class OpenAiEncoding {
        static final Encoding VALUE = Encodings.newLazyEncodingRegistry().getEncoding(EncodingType.O200K_BASE);
    }

    public static TokenUsage resolveChat(Usage providerUsage, Prompt prompt, String completionText) {
        return resolveChat(providerUsage, prompt, completionText, null);
    }

    static TokenUsage resolveChat(Usage providerUsage, Prompt prompt, String completionText, String model) {
        TokenUsage actual = fromProviderUsage(providerUsage);
        if (actual != null) {
            return actual;
        }
        Estimator estimator = Estimator.forModel(model);
        int promptEst;
        int completionEst;
        try {
            promptEst = estimatePromptTokens(prompt, estimator);
            completionEst = estimator.count(completionText);
        } catch (RuntimeException | LinkageError unavailable) {
            if (estimator != Estimator.O200K_BASE) throw unavailable;
            promptEst = estimatePromptTokens(prompt);
            completionEst = estimateTextTokens(completionText);
        }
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
        // Missing directions or totals are not receipts for zero-cost tokens.
        return new TokenUsage(prompt, completion, total, UsageSource.ACTUAL);
    }

    public static int estimatePromptTokens(Prompt prompt) {
        return estimatePromptTokens(prompt, Estimator.CJK_HEURISTIC);
    }

    static int estimatePromptTokens(Prompt prompt, Estimator estimator) {
        if (prompt == null || prompt.getInstructions() == null || prompt.getInstructions().isEmpty()) {
            return 0;
        }
        int total = 0;
        for (Message message : prompt.getInstructions()) {
            if (message == null) {
                continue;
            }
            int msgTokens = estimator.count(message.getText());
            if (message instanceof AssistantMessage assistant) {
                for (var call : assistant.getToolCalls()) {
                    msgTokens += estimator.count(call.id()) + estimator.count(call.name()) + estimator.count(call.arguments());
                }
            }
            if (message instanceof ToolResponseMessage tools) {
                for (var result : tools.getResponses()) {
                    msgTokens += estimator.count(result.id()) + estimator.count(result.name()) + estimator.count(result.responseData());
                }
            }
            if (msgTokens > 0) {
                // Small per-message framing overhead.
                total += msgTokens + 4;
            }
        }
        if (prompt.getOptions() instanceof ToolCallingChatOptions tools && tools.getToolCallbacks() != null) {
            for (var tool : tools.getToolCallbacks()) {
                var def = tool.getToolDefinition();
                if (def == null) continue;
                total += estimator.count(def.name()) + estimator.count(def.description()) + estimator.count(def.inputSchema());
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
