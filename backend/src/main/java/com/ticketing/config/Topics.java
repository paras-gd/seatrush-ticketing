package com.ticketing.config;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
public class Topics {
    public static final String EVENTS = "ticketing.events";
    public static final String WAITING_ROOM = "waiting-room.joins";

    @Bean
    NewTopic eventsTopic() {
        return TopicBuilder.name(EVENTS).partitions(3).replicas(1).build();
    }

    @Bean
    NewTopic waitingRoomTopic() {
        return TopicBuilder.name(WAITING_ROOM).partitions(3).replicas(1).build();
    }
}
