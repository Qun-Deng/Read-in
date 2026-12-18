package com.readingagent.modules.plan.replan;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.scheduling.ClusterTasks;
import com.readingagent.common.scheduling.TaskCancellation;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(
        name = "plan.replan.schedule.enabled",
        havingValue = "true",
        matchIfMissing = true)
public class PlanReplanScheduler {
    private static final Logger log = LoggerFactory.getLogger(PlanReplanScheduler.class);

    private final ReadingPlanStore store;
    private final PlanReplanService replans;
    private final int batchSize;
    private long lastUserId;
    @org.springframework.beans.factory.annotation.Autowired
    private ClusterTasks cluster;

    public PlanReplanScheduler(
            ReadingPlanStore store,
            PlanReplanService replans,
            @Value("${plan.replan.schedule.batch-size:20}") int batchSize) {
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be positive");
        }
        this.store = store;
        this.replans = replans;
        this.batchSize = batchSize;
    }

    @Scheduled(
            scheduler = "planReplanSchedulerPool",
            fixedDelayString = "${plan.replan.schedule.interval-ms:3600000}",
            initialDelayString = "${plan.replan.schedule.initial-delay-ms:60000}")
    public void evaluateActivePlans() {
        if (cluster==null) evaluateBatch();
        else cluster.exclusive("reading-plan",this::evaluateBatch);
    }

    private void evaluateBatch() {
        TaskCancellation.check();
        for (Long userId : nextBatch()) {
            TaskCancellation.check();
            if (cluster != null) cluster.checkCurrent();
            try {
                UserContext.runAs(userId, replans::evaluateScheduled);
            } catch (BusinessException exception) {
                if (exception.getCode() != 409) {
                    log.warn("Scheduled plan evaluation failed with code {}", exception.getCode());
                }
            } catch (RuntimeException exception) {
                TaskCancellation.propagate(exception);
                log.error("Scheduled plan evaluation failed", exception);
            }
        }
    }

    private List<Long> nextBatch() {
        long cursor = lastUserId;
        List<Long> users = new ArrayList<>(
                store.activePlanUserIdsForScheduler(cursor, batchSize));
        if (users.size() < batchSize) {
            int remaining = batchSize - users.size();
            List<Long> wrapped = store.activePlanUserIdsForScheduler(0, remaining).stream()
                    .filter(userId -> userId <= cursor)
                    .toList();
            if (!wrapped.isEmpty()) {
                users.addAll(wrapped);
            }
        }
        if (!users.isEmpty()) {
            lastUserId = users.getLast();
        }
        return users;
    }
}
