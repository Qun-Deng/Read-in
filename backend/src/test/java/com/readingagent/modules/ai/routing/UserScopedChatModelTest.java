package com.readingagent.modules.ai.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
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
}
