package com.readingagent.modules.readingagent.engine;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiGatewayService;
import com.readingagent.modules.ai.gateway.AiPhase;
import org.springframework.ai.chat.model.ChatModel;
import com.readingagent.modules.readingagent.context.PromptEnvelope;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import java.util.List;
import java.util.Locale;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;

final class AnswerGeneration {
    private AnswerGeneration() {}

    static Flux<String> streamAnswer(RunState run, ChatModel model, PromptEnvelope envelope, String instruction) {
        String system = envelope.staticPrefixSystemPrompt() + (instruction.isEmpty() ? "" : "\n" + instruction);
        AiCallContext.Snapshot answerContext = AiCallContext.current().withTaskAndPhase(run.task.name(), AiPhase.ANSWER);
        var prompt = prompt(run.task, system, envelope, false);
        run.budget.reserveChat();
        var tokens = generate(model, prompt, answerContext);
        // Only an empty generation may use the one recovery slot. No replay of tools, actions or partial streams.
        boolean checked = !envelope.sentences().isEmpty();
        if (!run.registry.actions().isEmpty() || !run.budget.canRecoverAnswer(checked)) {
            return tokens;
        }
        return tokens.switchIfEmpty(Flux.defer(() -> AiCallContext.callWith(answerContext, () -> {
            if (!run.budget.reserveRecovery(checked)) return Flux.<String>empty();
            var shortPrompt = prompt(run.task, system, envelope, true);
            return UserContext.callAs(run.scope.userId(), () -> generate(model, shortPrompt, answerContext));
        })).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic()));
    }

    private static Flux<String> generate(ChatModel model, Prompt prompt, AiCallContext.Snapshot context) {
        return visible(AiCallContext.callWith(context, () -> model.stream(prompt)));
    }

    static Prompt prompt(Task task, String system, PromptEnvelope envelope, boolean recovery) {
        int tokens = switch (task) {
            case EXPLAIN_SELECTION -> 2048;
            case CROSS_BOOK_COMPARE -> 4096;
            default -> 3200;
        };
        if (recovery) {
            tokens = 4096;
            system += "\n直接给出最短有依据的答案，不展开推理。";
        }
        var options = envelope.sentences().isEmpty() ? ToolCallingChatOptions.builder().maxTokens(tokens).build()
                : AiGatewayService.structuredOptions(tokens);
        return new Prompt(List.of(new SystemMessage(system), new UserMessage(envelope.dynamicUserPrompt())), options);
    }

    static String reason(ChatResponse response) {
        var result = response.getResult();
        if (result == null || result.getMetadata() == null) return "";
        String reason = result.getMetadata().getFinishReason();
        return reason == null ? "" : reason.strip().toLowerCase(Locale.ROOT);
    }

    static boolean truncated(String reason) {
        return "length".equals(reason) || "max_tokens".equals(reason) || "max_output_tokens".equals(reason);
    }

    /** A normal publisher completion may still mean a provider length stop. Preserve the final text delta. */
    static Flux<String> visible(Flux<ChatResponse> responses) {
        return Flux.defer(() -> {
            var state = new Finish();
            return responses.mapNotNull(response -> {
                var result = response.getResult();
                String reason = reason(response);
                if (truncated(reason)) state.truncated = true;
                if ("content_filter".equals(reason) || "safety".equals(reason)) {
                    throw new BusinessException(422, "模型未能完成回答，请调整问题。");
                }
                String text = result == null || result.getOutput() == null ? null : result.getOutput().getText();
                if (text == null || text.isEmpty() || (!state.visible && text.isBlank())) return null;
                state.visible = true;
                return text;
            }).concatWith(Flux.defer(() -> state.visible && state.truncated
                    ? Flux.error(new BusinessException(422, "回答达到长度上限，未保存。请缩小问题范围后重新生成。"))
                    : Flux.empty()));
        });
    }

    private static final class Finish {
        boolean truncated;
        boolean visible;
    }
}
