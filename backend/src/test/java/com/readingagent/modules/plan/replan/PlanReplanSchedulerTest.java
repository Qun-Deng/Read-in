package com.readingagent.modules.plan.replan;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
        when(store.activePlanUserIdsForScheduler(0, 20)).thenReturn(List.of(11L, 12L, 13L));
        when(store.activePlanUserIdsForScheduler(0, 17)).thenReturn(List.of());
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

    @Test
    void cancellationStopsTheBatchAndRestoresThePreviousReader() {
        var store = mock(ReadingPlanStore.class);
        var replans = mock(PlanReplanService.class);
        when(store.activePlanUserIdsForScheduler(0, 2)).thenReturn(List.of(11L, 12L));
        when(replans.evaluateScheduled()).thenThrow(new CancellationException());
        UserContext.setUserId(99L);
        var scheduler = new PlanReplanScheduler(store, replans, 2);
        assertThatThrownBy(scheduler::evaluateActivePlans).isInstanceOf(CancellationException.class);
        verify(replans).evaluateScheduled();
        assertThat(UserContext.getUserId()).isEqualTo(99L);
    }

    @Test
    void rotatesToTheNextBatchAndWrapsAtTheEnd() {
        ReadingPlanStore store = mock(ReadingPlanStore.class);
        PlanReplanService replans = mock(PlanReplanService.class);
        when(store.activePlanUserIdsForScheduler(0, 2)).thenReturn(List.of(11L, 12L));
        when(store.activePlanUserIdsForScheduler(12, 2)).thenReturn(List.of(20L));
        when(store.activePlanUserIdsForScheduler(0, 1)).thenReturn(List.of(11L));
        List<Long> observedUsers = new ArrayList<>();
        doAnswer(invocation -> {
            observedUsers.add(UserContext.getUserId());
            return null;
        }).when(replans).evaluateScheduled();
        PlanReplanScheduler scheduler = new PlanReplanScheduler(store, replans, 2);

        scheduler.evaluateActivePlans();
        scheduler.evaluateActivePlans();

        assertThat(observedUsers).containsExactly(11L, 12L, 20L, 11L);
        verify(replans, times(4)).evaluateScheduled();
    }
}
