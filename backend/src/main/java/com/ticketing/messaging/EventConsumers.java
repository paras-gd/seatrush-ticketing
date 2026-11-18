package com.ticketing.messaging;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.config.Topics;
import com.ticketing.service.SseHub;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * Independent consumer groups reacting to domain events published through the outbox:
 * audit trail, notifications, live dashboard counters, and real-time seat updates for browsers.
 * All handlers are idempotent because delivery is at-least-once.
 */
@Component
public class EventConsumers {
    private static final Logger log = LoggerFactory.getLogger(EventConsumers.class);

    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final ObjectMapper om;
    private final SseHub sse;

    public EventConsumers(JdbcTemplate jdbc, StringRedisTemplate redis, ObjectMapper om, SseHub sse) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.om = om;
        this.sse = sse;
    }

    // ---------------- audit trail ----------------
    @KafkaListener(topics = Topics.EVENTS, groupId = "audit-service", concurrency = "3")
    public void audit(String message) throws Exception {
        JsonNode e = om.readTree(message);
        jdbc.update("""
                insert into audit_log(outbox_id, event_type, aggregate_id, event_id, payload)
                values (?,?,?,?,?) on conflict (outbox_id) do nothing
                """, e.get("id").asLong(), e.get("type").asText(), UUID.fromString(e.get("aggregateId").asText()),
                UUID.fromString(e.get("eventId").asText()), e.get("data").toString());
    }

    // ---------------- notifications (mock e-mail / in-app) ----------------
    @KafkaListener(topics = Topics.EVENTS, groupId = "notification-service", concurrency = "3")
    public void notifications(String message) throws Exception {
        JsonNode e = om.readTree(message);
        String type = e.get("type").asText();
        JsonNode d = e.get("data");
        String subject;
        String body;
        switch (type) {
            case "BookingConfirmed" -> {
                String name = jdbc.queryForList("select name from events where id = ?", String.class,
                        UUID.fromString(e.get("eventId").asText())).stream().findFirst().orElse("your event");
                int seats = d.get("seatIds").size();
                subject = "Booking confirmed: " + name;
                body = "Your payment went through. " + seats + " ticket" + (seats == 1 ? "" : "s")
                        + " for " + name + " are ready in My Tickets. Total: $"
                        + String.format("%.2f", d.get("totalCents").asInt() / 100.0);
            }
            case "PaymentFailed" -> {
                subject = "Payment failed";
                body = "We couldn't take payment (" + d.get("reason").asText() + "). Your seats were released.";
            }
            case "HoldExpired" -> {
                subject = "Your seat hold expired";
                body = "The time limit ran out and the seats were released back to everyone.";
            }
            default -> {
                return;
            }
        }
        UUID user = UUID.fromString(d.get("userId").asText());
        int n = jdbc.update("""
                insert into notifications(id, user_id, outbox_id, subject, body) values (?,?,?,?,?)
                on conflict (outbox_id, user_id) do nothing
                """, UUID.randomUUID(), user, e.get("id").asLong(), subject, body);
        if (n > 0) log.info("[MAIL] to user {} - {}", user, subject);
    }

    // ---------------- dashboard counters (Redis) ----------------
    @KafkaListener(topics = Topics.EVENTS, groupId = "dashboard-service", concurrency = "3")
    public void dashboard(String message) throws Exception {
        JsonNode e = om.readTree(message);
        UUID eventId = UUID.fromString(e.get("eventId").asText());
        String seen = "dash:seen:" + e.get("id").asLong();
        Boolean first = redis.opsForValue().setIfAbsent(seen, "1", Duration.ofDays(1));
        if (!Boolean.TRUE.equals(first)) return;
        String key = "stats:" + eventId;
        JsonNode d = e.get("data");
        switch (e.get("type").asText()) {
            case "BookingConfirmed" -> {
                redis.opsForHash().increment(key, "ticketsSold", d.get("seatIds").size());
                redis.opsForHash().increment(key, "revenueCents", d.get("totalCents").asLong());
                redis.opsForHash().increment(key, "bookings", 1);
            }
            case "PaymentFailed" -> redis.opsForHash().increment(key, "failedPayments", 1);
            case "SeatsHeld" -> redis.opsForHash().increment(key, "holdsCreated", 1);
            case "HoldExpired" -> redis.opsForHash().increment(key, "holdsExpired", 1);
            default -> {
                return;
            }
        }
        sse.broadcast(SseHub.Kind.DASHBOARD, eventId, "stats", Map.of("type", e.get("type").asText()));
    }

    // ---------------- real-time seat updates for connected browsers ----------------
    @KafkaListener(topics = Topics.EVENTS, groupId = "realtime-#{T(java.util.UUID).randomUUID().toString()}",
            properties = "auto.offset.reset=latest")
    public void realtime(String message) throws Exception {
        JsonNode e = om.readTree(message);
        JsonNode d = e.get("data");
        if (!d.has("seatIds") || !d.has("status")) return;
        UUID eventId = UUID.fromString(e.get("eventId").asText());
        List<String> ids = new java.util.ArrayList<>();
        d.get("seatIds").forEach(n -> ids.add(n.asText()));
        if (ids.isEmpty()) return;
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("seatIds", ids);
        payload.put("status", d.get("status").asText());
        sse.broadcast(SseHub.Kind.SEATS, eventId, "seats", payload);
    }
}
