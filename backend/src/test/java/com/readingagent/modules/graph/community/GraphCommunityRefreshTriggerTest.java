package com.readingagent.modules.graph.community;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class GraphCommunityRefreshTriggerTest {

    @Test
    void triggersAsyncRebuildExactlyWhenMutationThresholdIsReached() throws Exception {
        GraphCommunityService communityService = mock(GraphCommunityService.class);
        CountDownLatch rebuilt = new CountDownLatch(1);
        when(communityService.rebuildForUser(42L)).thenAnswer(invocation -> {
            rebuilt.countDown();
            return List.of();
        });

        GraphCommunityRefreshTrigger trigger = new GraphCommunityRefreshTrigger(
                communityService, Thread::startVirtualThread, true, 3);

        assertThat(trigger.recordMutation(42L)).isFalse();
        assertThat(trigger.recordMutation(42L)).isFalse();
        verify(communityService, never()).rebuildForUser(42L);

        assertThat(trigger.recordMutation(42L)).isTrue();
        assertThat(rebuilt.await(5, TimeUnit.SECONDS)).isTrue();
        verify(communityService).rebuildForUser(42L);
    }

    @Test
    void rejectionReleasesTheReaderSlotAndPreservesThePendingCount() {
        var service = mock(GraphCommunityService.class);
        var reject = new AtomicBoolean(true);
        var trigger = new GraphCommunityRefreshTrigger(service, task -> {
            if (reject.getAndSet(false)) throw new RejectedExecutionException();
            task.run();
        }, true, 2);
        assertThat(trigger.recordMutation(5)).isFalse();
        assertThat(trigger.recordMutation(5)).isFalse();
        verify(service, never()).rebuildForUser(5);
        assertThat(trigger.recordMutation(5)).isTrue();
        verify(service).rebuildForUser(5);
    }

    @Test
    void doesNothingWhenDisabled() {
        GraphCommunityService communityService = mock(GraphCommunityService.class);
        GraphCommunityRefreshTrigger trigger = new GraphCommunityRefreshTrigger(communityService, Runnable::run, false, 1);

        assertThat(trigger.recordMutation(99L)).isFalse();
        verify(communityService, never()).rebuildForUser(99L);
    }
}
