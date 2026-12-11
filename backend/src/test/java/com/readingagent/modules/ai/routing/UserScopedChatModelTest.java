package com.readingagent.modules.ai.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.ai.crypto.ApiKeyEncryptor;
import io.micrometer.observation.ObservationRegistry;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import reactor.core.publisher.Flux;

class UserScopedChatModelTest {

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void delegatesCallsAndStreamsToResolvedUserModel() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        ChatModel userModel = mock(ChatModel.class);
        Prompt prompt = new Prompt("hello");
        ChatResponse response = mock(ChatResponse.class);
        when(router.resolveChatModel(42L)).thenReturn(userModel);
        when(userModel.call(prompt)).thenReturn(response);
        when(userModel.stream(prompt)).thenReturn(Flux.just(response));

        UserScopedChatModel scoped = new UserScopedChatModel(router);
        assertThat(scoped.getDefaultOptions()).isNull();

        ChatResponse callResult = UserContext.callAs(42L, () -> scoped.call(prompt));
        ChatResponse streamResult = UserContext.callAs(42L, () -> scoped.stream(prompt).blockFirst());

        assertThat(callResult).isSameAs(response);
        assertThat(streamResult).isSameAs(response);
        assertThat(UserContext.getUserId()).isNull();
        verify(userModel).call(prompt);
        verify(userModel).stream(prompt);
    }

    @Test
    void throwsServiceUnavailableWhenNoChatModelConfigured() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        when(router.resolveChatModel(null)).thenReturn(null);

        UserScopedChatModel scoped = new UserScopedChatModel(router);

        assertThatThrownBy(() -> scoped.call(new Prompt("hello")))
                .isInstanceOf(BusinessException.class)
                .extracting("code")
                .isEqualTo(503);
    }

    @Test
    void userContextRunAsRestoresPreviousUserOnException() {
        UserContext.setUserId(1L);
        assertThatThrownBy(() -> UserContext.runAs(2L, () -> {
            assertThat(UserContext.getUserId()).isEqualTo(2L);
            throw new IllegalStateException("boom");
        })).isInstanceOf(IllegalStateException.class);
        assertThat(UserContext.getUserId()).isEqualTo(1L);
    }

    @Test
    void preservesToolCallingOptionsAndAppliesUserDefaultModelForOpenAiDelegate() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        OpenAiChatModel userModel = mock(OpenAiChatModel.class);
        ToolCallback callback = mock(ToolCallback.class);
        ChatResponse response = mock(ChatResponse.class);

        when(router.resolveChatModel(42L)).thenReturn(userModel);
        when(userModel.getDefaultOptions()).thenReturn(
                OpenAiChatOptions.builder().model("deepseek-v4-pro").build());
        when(userModel.call(any(Prompt.class))).thenReturn(response);

        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
                .toolCallbacks(List.of(callback))
                .toolNames(Set.of("search_passages"))
                .toolContext(Map.of("userId", 42L, "maxChunkIndex", 15))
                .internalToolExecutionEnabled(false)
                .temperature(0.2)
                .build();
        Prompt prompt = new Prompt("Who is Salamano?", options);

        UserScopedChatModel scoped = new UserScopedChatModel(router);
        ChatResponse result = UserContext.callAs(42L, () -> scoped.call(prompt));
        assertThat(result).isSameAs(response);

        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(userModel).call(captor.capture());
        assertThat(captor.getValue().getOptions()).isInstanceOf(OpenAiChatOptions.class);
        OpenAiChatOptions forwarded = (OpenAiChatOptions) captor.getValue().getOptions();
        assertThat(forwarded.getModel()).isEqualTo("deepseek-v4-pro");
        assertThat(forwarded.getInternalToolExecutionEnabled()).isFalse();
        assertThat(forwarded.getToolCallbacks()).containsExactly(callback);
        assertThat(forwarded.getToolNames()).containsExactly("search_passages");
        assertThat(forwarded.getToolContext()).containsEntry("userId", 42L).containsEntry("maxChunkIndex", 15);
        assertThat(forwarded.getTemperature()).isEqualTo(0.2);
    }

    @Test
    void fillsMissingModelOnOpenAiChatOptionsWithoutMutatingIncomingOptions() {
        UserAiModelRouter router = mock(UserAiModelRouter.class);
        OpenAiChatModel userModel = mock(OpenAiChatModel.class);
        when(router.resolveChatModel(7L)).thenReturn(userModel);
        when(userModel.getDefaultOptions()).thenReturn(
                OpenAiChatOptions.builder().model("deepseek-flash").build());
        when(userModel.call(any(Prompt.class))).thenReturn(mock(ChatResponse.class));

        OpenAiChatOptions incoming = OpenAiChatOptions.builder()
                .internalToolExecutionEnabled(false)
                .toolContext(Map.of("userId", 7L))
                .build();
        UserScopedChatModel scoped = new UserScopedChatModel(router);
        UserContext.callAs(7L, () -> scoped.call(new Prompt("hi", incoming)));

        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(userModel).call(captor.capture());
        OpenAiChatOptions forwarded = (OpenAiChatOptions) captor.getValue().getOptions();
        assertThat(forwarded.getModel()).isEqualTo("deepseek-flash");
        assertThat(forwarded.getInternalToolExecutionEnabled()).isFalse();
        assertThat(forwarded.getToolContext()).containsEntry("userId", 7L);
        assertThat(incoming.getModel()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void routerBuildsPerUserOpenAiModelWithToolCallingManagerAndObservationRegistry() {
        ObjectProvider<OpenAiChatModel> systemProvider = mock(ObjectProvider.class);
        ObjectProvider<ToolCallingManager> tcmProvider = mock(ObjectProvider.class);
        ObjectProvider<ObservationRegistry> obsProvider = mock(ObjectProvider.class);
        when(tcmProvider.getIfAvailable()).thenReturn(ToolCallingManager.builder().build());
        when(obsProvider.getIfAvailable()).thenReturn(ObservationRegistry.NOOP);

        UserAiModelRouter router = new UserAiModelRouter(
                mock(JdbcTemplate.class),
                mock(ApiKeyEncryptor.class),
                systemProvider,
                "https://api.deepseek.com",
                tcmProvider,
                obsProvider);

        OpenAiChatModel model = router.buildUserOpenAiModel("deepseek-v4-pro", "sk-test-1234567890");
        assertThat(model).isNotNull();
        assertThat(model.getDefaultOptions().getModel()).isEqualTo("deepseek-v4-pro");
    }
}
