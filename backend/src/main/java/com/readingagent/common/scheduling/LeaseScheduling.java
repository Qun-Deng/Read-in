package com.readingagent.common.scheduling;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods=false)
public class LeaseScheduling {
    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        return scheduler("scheduled-",2);
    }

    @Bean
    ThreadPoolTaskScheduler leaseScheduler() {
        return scheduler("heartbeat-",3);
    }

    @Bean
    ThreadPoolTaskScheduler knowledgeBackfillSchedulerPool() {
        return scheduler("knowledge-backfill-", 1);
    }

    @Bean
    ThreadPoolTaskScheduler planReplanSchedulerPool() {
        return scheduler("plan-replan-", 1);
    }

    @Bean
    ThreadPoolTaskExecutor memoryExecutor() {
        return worker("memory-", 2, 32);
    }

    @Bean
    ThreadPoolTaskExecutor graphCommunityExecutor() {
        return worker("graph-community-", 2, 16);
    }

    private ThreadPoolTaskExecutor worker(String prefix, int threads, int capacity) {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix(prefix);
        executor.setCorePoolSize(threads);
        executor.setMaxPoolSize(threads);
        executor.setQueueCapacity(capacity);
        executor.setStrictEarlyShutdown(true);
        return executor;
    }

    private ThreadPoolTaskScheduler scheduler(String prefix,int threads) {
        var result=new ThreadPoolTaskScheduler();
        result.setThreadNamePrefix(prefix);
        result.setPoolSize(threads);
        result.setRemoveOnCancelPolicy(true);
        return result;
    }
}
