package com.readingagent.modules.pipeline.config;

import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "pipeline.rabbit.initialize-on-startup", havingValue = "true", matchIfMissing = true)
public class RabbitTopologyInitializer implements ApplicationRunner {
    private final RabbitAdmin rabbitAdmin;

    public RabbitTopologyInitializer(RabbitAdmin rabbitAdmin) {
        this.rabbitAdmin = rabbitAdmin;
    }

    @Override
    public void run(ApplicationArguments args) {
        rabbitAdmin.initialize();
    }
}
