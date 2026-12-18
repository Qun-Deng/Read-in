package com.readingagent.modules.reflection.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.reflection.model.dto.CreateReflectionRequest;
import com.readingagent.modules.reflection.model.dto.UpdateReflectionRequest;
import com.readingagent.modules.reflection.service.ReflectionService;
import org.junit.jupiter.api.Test;

class ReflectionControllerTest {
    @Test
    void onlyCreateAndUpdateShareTheCurrentReadersRequestBudget() {
        var service = mock(ReflectionService.class);
        var controller = new ReflectionController(service, new AiRateLimiter(true, 1, 1));
        var create = new CreateReflectionRequest(null, null, "first");
        var update = new UpdateReflectionRequest("second");
        UserContext.runAs(1L, () -> {
            controller.create(7L, create);
            rejected(() -> controller.update(8L, update));
            controller.list(null, 1, 20);
            controller.delete(8L);
        });
        UserContext.runAs(2L, () -> {
            controller.update(9L, update);
            rejected(() -> controller.create(10L, create));
        });
        verify(service).create(7L, create);
        verify(service).update(9L, update);
        verify(service).list(null, 1, 20);
        verify(service).delete(8L);
        verifyNoMoreInteractions(service);
    }

    private static void rejected(Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(
                BusinessException.class, error -> assertThat(error.getCode()).isEqualTo(429));
    }
}
