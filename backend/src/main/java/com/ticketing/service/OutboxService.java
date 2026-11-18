package com.ticketing.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Writes domain events to the outbox table. Always call inside the business transaction. */
@Service
public class OutboxService {
    private final JdbcTemplate jdbc;
    private final ObjectMapper om;

    public OutboxService(JdbcTemplate jdbc, ObjectMapper om) {
        this.jdbc = jdbc;
        this.om = om;
    }

    public void add(String aggregateType, UUID aggregateId, UUID eventId, String type, Map<String, Object> data) {
        try {
            jdbc.update("insert into outbox(aggregate_type, aggregate_id, event_id, event_type, payload) values (?,?,?,?,?)",
                    aggregateType, aggregateId, eventId, type, om.writeValueAsString(data));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
