package com.ticketing.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ticketing.config.Topics;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Transactional outbox relay. Business transactions insert rows into `outbox`; this worker publishes them to
 * Kafka (at-least-once) and marks them published only after the broker acknowledged them.
 */
@Component
@ConditionalOnProperty(name = "app.outbox-relay-enabled", havingValue = "true", matchIfMissing = true)
public class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 200;

    private final JdbcTemplate jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper om;
    private final TransactionTemplate tx;

    public OutboxRelay(JdbcTemplate jdbc, KafkaTemplate<String, String> kafka, ObjectMapper om, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.om = om;
        this.tx = tx;
    }

    @Scheduled(fixedDelay = 150)
    public void relay() {
        try {
            Integer n;
            do {
                n = tx.execute(s -> publishBatch());
            } while (n != null && n >= BATCH);
        } catch (Exception e) {
            log.warn("outbox relay failed (will retry): {}", e.toString());
        }
    }

    private int publishBatch() {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                select id, aggregate_id, event_id, event_type, payload, created_at
                from outbox where published = false order by id limit %d for update skip locked
                """.formatted(BATCH));
        if (rows.isEmpty()) return 0;
        try {
            List<CompletableFuture<?>> futures = new ArrayList<>();
            List<Object[]> ids = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                ObjectNode env = om.createObjectNode();
                env.put("id", ((Number) r.get("id")).longValue());
                env.put("type", (String) r.get("event_type"));
                env.put("aggregateId", r.get("aggregate_id").toString());
                env.put("eventId", r.get("event_id").toString());
                env.put("occurredAt", ((Timestamp) r.get("created_at")).toInstant().toString());
                env.set("data", om.readTree((String) r.get("payload")));
                futures.add(kafka.send(Topics.EVENTS, r.get("event_id").toString(), om.writeValueAsString(env)));
                ids.add(new Object[]{r.get("id")});
            }
            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).get(15, TimeUnit.SECONDS);
            jdbc.batchUpdate("update outbox set published = true where id = ?", ids);
        } catch (Exception e) {
            throw new IllegalStateException("kafka publish failed", e);
        }
        return rows.size();
    }
}
