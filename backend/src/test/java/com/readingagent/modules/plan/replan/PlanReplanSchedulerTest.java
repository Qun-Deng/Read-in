package com.readingagent.modules.plan.replan;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlanReplanSchedulerTest {
    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void evaluatesEachActiveUserWithIsolatedContextAndContinuesAfterFailure() {
        ReadingPlanStore store = mock(ReadingPlanStore.class);
        PlanReplanService replans = mock(PlanReplanService.class);
        when(store.activePlanUserIdsForScheduler(20)).thenReturn(List.of(11L, 12L, 13L));
        List<Long> observedUsers = new ArrayList<>();
        AtomicInteger calls = new AtomicInteger();
        doAnswer(invocation -> {
            observedUsers.add(UserContext.getUserId());
            int call = calls.incrementAndGet();
            if (call == 2) {
                throw new BusinessException(409, "No changes");
            }
            if (call == 3) {
                throw new BusinessException(409, "No changes");
            }
            return null;
        }).when(replans).evaluateScheduled();
        PlanReplanScheduler scheduler = new PlanReplanScheduler(store, replans, 20);

        scheduler.evaluateActivePlans();

        assertThat(observedUsers).containsExactly(11L, 12L, 13L);
        assertThat(UserContext.getUserId()).isNull();
        verify(replans, times(3)).evaluateScheduled();
    }
}
