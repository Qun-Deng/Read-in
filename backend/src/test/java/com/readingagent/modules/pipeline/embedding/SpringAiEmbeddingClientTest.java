package com.readingagent.modules.pipeline.embedding;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.gateway.AiBudgetGuard;
import com.readingagent.modules.ai.gateway.AiBudgetGuard.BudgetDecision;
import com.readingagent.modules.ai.gateway.AiCallContext;
import com.readingagent.modules.ai.gateway.AiPhase;
import com.readingagent.modules.ai.gateway.AiPricingCatalog;
import com.readingagent.modules.ai.gateway.AiUsageLedger;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallStatus;
import com.readingagent.modules.ai.gateway.AiUsageLedger.CallType;
import com.readingagent.modules.ai.gateway.AiUsageLedger.UsageEvent;
import com.readingagent.modules.ai.gateway.TokenUsageEstimator.UsageSource;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingResponse;
import org.springframework.ai.embedding.EmbeddingResponseMetadata;
import org.springframework.ai.retry.NonTransientAiException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SpringAiEmbeddingClientTest {
    private final EmbeddingModel model = mock(EmbeddingModel.class);

    @Test
    void endpoint404StartsDistinctCooldownBeforeAnotherProviderOrBudgetCall() {
        var input = List.of("query");
        var missing = new NonTransientAiException("HTTP 404 - model_not_found");
        when(model.embedForResponse(input)).thenThrow(missing);
        var budget = mock(AiBudgetGuard.class);
        when(budget.evaluate(null, null, AiPhase.EMBEDDING, false)).thenReturn(BudgetDecision.allow());
        var client = new SpringAiEmbeddingClient(model, "bge", 1536, "", false,
                Optional.empty(), Optional.of(budget), Optional.empty(), Optional.empty());

        assertThatThrownBy(() -> client.embed(input)).isSameAs(missing);
        assertThatThrownBy(() -> client.embed(input)).isInstanceOf(EmbeddingCooldownException.class);
        verify(model).embedForResponse(input);
        verify(budget).evaluate(null, null, AiPhase.EMBEDDING, false);
    }

    @Test
    void permissionFailureWithMisleadingDetailDoesNotDisableOtherRequests() {
        var input = List.of("query");
        var denied = new NonTransientAiException("HTTP 403 - model does not exist or no access");
        when(model.embedForResponse(input)).thenThrow(denied);
        var client = new SpringAiEmbeddingClient(model, "bge", 1536, "", false);
        assertThatThrownBy(() -> client.embed(input)).isSameAs(denied);
        assertThatThrownBy(() -> client.embed(input)).isSameAs(denied);
    }

    @Test
    void zeroPadsSmallerModelsWithoutChangingCosineSimilarity() {
        when(model.embed(List.of("a", "b"))).thenReturn(List.of(new float[]{3, 4}, new float[]{4, 3}));
        var client = new SpringAiEmbeddingClient(model, "small", 6, "", true);

        List<float[]> vectors = client.embed(List.of("a", "b"));

        assertThat(vectors.get(0)).containsExactly(3, 4, 0, 0, 0, 0);
        assertThat(cosine(vectors.get(0), vectors.get(1))).isEqualTo(24f / 25f);
    }

    @Test
    void leavesVectorsAloneWithoutZeroPadding() {
        when(model.embed(List.of("a"))).thenReturn(List.of(new float[]{3, 4}));

        assertThat(new SpringAiEmbeddingClient(model, "small", 6, "", false).embed(List.of("a")).getFirst())
                .hasSize(2);
    }

    @Test
    void prefixesOnlyQueriesWithTheInstruction() {
        var client = new SpringAiEmbeddingClient(model, "bge", 6, "为这个句子生成表示以用于检索相关文章：", false);

        assertThat(EmbeddingClient.queryText(client, "狗")).isEqualTo("为这个句子生成表示以用于检索相关文章：狗");
        assertThat(EmbeddingClient.queryText(new SpringAiEmbeddingClient(model, "m", 6, "", false), "狗"))
                .isEqualTo("狗");
    }

    @Test
    void recordsActualEmbeddingUsageCorrelatedWithRunContextAndRespectsBudget() {
        Usage usage = new Usage() {
            @Override public Integer getPromptTokens() { return 42; }
            @Override public Integer getCompletionTokens() { return 0; }
            @Override public Integer getTotalTokens() { return 42; }
            @Override public Object getNativeUsage() { return null; }
        };
        EmbeddingResponse response = new EmbeddingResponse(
                List.of(new Embedding(new float[]{1f, 2f}, 0)),
                new EmbeddingResponseMetadata("text-embedding-3-small", usage));
        when(model.embedForResponse(List.of("hello"))).thenReturn(response);

        AiUsageLedger ledger = mock(AiUsageLedger.class);
        AiBudgetGuard budgetGuard = mock(AiBudgetGuard.class);
        when(budgetGuard.evaluate(9L, 77L, AiPhase.EMBEDDING, false)).thenReturn(BudgetDecision.allow());

        var client = new SpringAiEmbeddingClient(
                model, "text-embedding-3-small", 2, "", false,
                Optional.empty(), Optional.of(budgetGuard), Optional.of(new AiPricingCatalog()), Optional.of(ledger));

        List<float[]> vectors = UserContext.callAs(9L, () -> AiCallContext.callWith(
                new AiCallContext.Snapshot(77L, null, null, "ENTITY_RECALL", AiPhase.OTHER),
                () -> client.embed(List.of("hello"))));
        assertThat(vectors).hasSize(1);

        ArgumentCaptor<UsageEvent> captor = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger).record(captor.capture());
        assertThat(captor.getValue().runId()).isEqualTo(77L);
        assertThat(captor.getValue().callType()).isEqualTo(CallType.EMBEDDING);
        assertThat(captor.getValue().phase()).isEqualTo(AiPhase.EMBEDDING);
        assertThat(captor.getValue().usage().source()).isEqualTo(UsageSource.ACTUAL);
        assertThat(captor.getValue().usage().promptTokens()).isEqualTo(42);
        assertThat(captor.getValue().costUsd()).isNotNull();

        when(budgetGuard.evaluate(9L, 77L, AiPhase.EMBEDDING, false))
                .thenReturn(BudgetDecision.deny("DAILY_TOKEN_LIMIT", "limit", false));
        assertThatThrownBy(() -> UserContext.callAs(9L, () -> AiCallContext.callWith(
                new AiCallContext.Snapshot(77L, null, null, "ENTITY_RECALL", AiPhase.OTHER),
                () -> client.embed(List.of("hello")))))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(429);
        ArgumentCaptor<UsageEvent> allCaptor = ArgumentCaptor.forClass(UsageEvent.class);
        verify(ledger, org.mockito.Mockito.times(2)).record(allCaptor.capture());
        assertThat(allCaptor.getAllValues().get(1).status()).isEqualTo(CallStatus.BUDGET_BLOCKED);
    }

    private static float cosine(float[] a, float[] b) {
        float dot = 0;
        float na = 0;
        float nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            na += a[i] * a[i];
            nb += b[i] * b[i];
        }
        return (float) (dot / Math.sqrt(na * nb));
    }
}
