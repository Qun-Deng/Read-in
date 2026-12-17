package com.readingagent.common.scheduling;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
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

    private ThreadPoolTaskScheduler scheduler(String prefix,int threads) {
        var result=new ThreadPoolTaskScheduler();
        result.setThreadNamePrefix(prefix);
        result.setPoolSize(threads);
        result.setRemoveOnCancelPolicy(true);
        return result;
    }
}
