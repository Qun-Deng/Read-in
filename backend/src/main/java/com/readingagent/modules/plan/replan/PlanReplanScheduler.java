package com.readingagent.modules.plan.replan;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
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
            fixedDelayString = "${plan.replan.schedule.interval-ms:3600000}",
            initialDelayString = "${plan.replan.schedule.initial-delay-ms:60000}")
    public void evaluateActivePlans() {
        for (Long userId : store.activePlanUserIdsForScheduler(batchSize)) {
            try {
                UserContext.setUserId(userId);
                replans.evaluateScheduled();
            } catch (BusinessException exception) {
                if (exception.getCode() != 409) {
                    log.warn("Scheduled plan evaluation failed with code {}", exception.getCode());
                }
            } catch (RuntimeException exception) {
                log.error("Scheduled plan evaluation failed", exception);
            } finally {
                UserContext.clear();
            }
        }
    }
}
