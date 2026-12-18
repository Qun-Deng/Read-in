package com.readingagent.common.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.readingagent.modules.graph.index.KnowledgeBackfillScheduler;
import com.readingagent.modules.plan.replan.PlanReplanScheduler;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

class LeaseSchedulingTest {
    @Test
    void scansUseDistinctSchedulersAndLeaveHeartbeatsAlone() throws Exception {
        assertThat(KnowledgeBackfillScheduler.class.getMethod("run").getAnnotation(Scheduled.class).scheduler())
                .isEqualTo("knowledgeBackfillSchedulerPool");
        assertThat(PlanReplanScheduler.class.getMethod("evaluateActivePlans").getAnnotation(Scheduled.class).scheduler())
                .isEqualTo("planReplanSchedulerPool");
        assertThat(ClusterTasks.class.getMethod("heartbeat").getAnnotation(Scheduled.class).scheduler())
                .isEqualTo("leaseScheduler");
    }

    @Test
    void saturationRejectsWithoutUsingCallerOrBlockingCommunityWork() throws Exception {
        var pools = new LeaseScheduling();
        var memory = pools.memoryExecutor();
        var community = pools.graphCommunityExecutor();
        var release = new CountDownLatch(1);
        memory.initialize();
        community.initialize();
        try {
            int capacity = memory.getMaxPoolSize() + memory.getQueueCapacity();
            for (int i = 0; i < capacity; i++) {
                memory.execute(() -> {
                    try {
                        release.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                    }
                });
            }
            assertThatThrownBy(() -> memory.execute(() -> {})).isInstanceOf(RejectedExecutionException.class);
            assertThat(community.submit(() -> Thread.currentThread().getName()).get(5, TimeUnit.SECONDS))
                    .startsWith("graph-community-");
        } finally {
            release.countDown();
            memory.destroy();
            community.destroy();
        }
    }
}
