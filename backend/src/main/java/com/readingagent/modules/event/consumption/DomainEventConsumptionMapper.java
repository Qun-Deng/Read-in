package com.readingagent.modules.event.consumption;

import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface DomainEventConsumptionMapper {

    @Insert("""
            INSERT INTO domain_event_consumptions (consumer_name, event_key)
            VALUES (#{consumerName}, #{eventKey})
            ON CONFLICT DO NOTHING
            """)
    int claim(
            @Param("consumerName") String consumerName,
            @Param("eventKey") String eventKey);
}
