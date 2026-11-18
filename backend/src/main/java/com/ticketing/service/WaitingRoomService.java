package com.ticketing.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.config.AppProps;
import com.ticketing.config.Topics;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

/**
 * Virtual waiting room.
 * join() -> Kafka topic (partitioned by event, so order is preserved) -> consumer appends to a Redis queue
 * -> the admitter moves users from the queue into the "admitted" set in controlled batches.
 * Only admitted users may place seat holds.
 */
@Service
public class WaitingRoomService {
    private static final Logger log = LoggerFactory.getLogger(WaitingRoomService.class);
    private static final String ACTIVE = "wr:active-events";

    private final StringRedisTemplate redis;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper om;
    private final AppProps props;

    public WaitingRoomService(StringRedisTemplate redis, KafkaTemplate<String, String> kafka, ObjectMapper om, AppProps props) {
        this.redis = redis;
        this.kafka = kafka;
        this.om = om;
        this.props = props;
    }

    private static String queue(UUID e) { return "wr:queue:" + e; }
    private static String admitted(UUID e) { return "wr:admitted:" + e; }
    private static String joined(UUID e) { return "wr:joined:" + e; }
    private static String seq(UUID e) { return "wr:seq:" + e; }

    public boolean isAdmitted(UUID eventId, UUID userId) {
        Double score = redis.opsForZSet().score(admitted(eventId), userId.toString());
        return score != null && score > System.currentTimeMillis();
    }

    public void release(UUID eventId, UUID userId) {
        redis.opsForZSet().remove(admitted(eventId), userId.toString());
    }

    public void leave(UUID eventId, UUID userId) {
        String u = userId.toString();
        redis.opsForZSet().remove(admitted(eventId), u);
        redis.opsForZSet().remove(queue(eventId), u);
        redis.opsForSet().remove(joined(eventId), u);
    }

    public Map<String, Object> join(UUID eventId, UUID userId) {
        String u = userId.toString();
        if (!isAdmitted(eventId, userId)) {
            Long added = redis.opsForSet().add(joined(eventId), u);
            if (added != null && added == 1L) {
                redis.opsForSet().add(ACTIVE, eventId.toString());
                kafka.send(Topics.WAITING_ROOM, eventId.toString(), "{\"eventId\":\"" + eventId + "\",\"userId\":\"" + u + "\"}");
            }
        }
        return status(eventId, userId);
    }

    public Map<String, Object> status(UUID eventId, UUID userId) {
        String u = userId.toString();
        Map<String, Object> out = new LinkedHashMap<>();
        Double exp = redis.opsForZSet().score(admitted(eventId), u);
        if (exp != null && exp > System.currentTimeMillis()) {
            out.put("state", "ADMITTED");
            out.put("secondsLeft", (long) ((exp - System.currentTimeMillis()) / 1000));
            return out;
        }
        Long rank = redis.opsForZSet().rank(queue(eventId), u);
        Long size = redis.opsForZSet().zCard(queue(eventId));
        if (rank != null) {
            out.put("state", "WAITING");
            out.put("position", rank + 1);
            out.put("queueSize", size == null ? 0 : size);
            return out;
        }
        if (Boolean.TRUE.equals(redis.opsForSet().isMember(joined(eventId), u))) {
            out.put("state", "WAITING");
            out.put("position", null);
            out.put("queueSize", size == null ? 0 : size);
            return out;
        }
        out.put("state", "NOT_IN_QUEUE");
        return out;
    }

    /** Kafka consumer: appends joins to the Redis queue in arrival order. Idempotent (ZADD NX). */
    @KafkaListener(topics = Topics.WAITING_ROOM, groupId = "waiting-room-service", concurrency = "3")
    public void onJoin(String message) throws Exception {
        JsonNode n = om.readTree(message);
        UUID eventId = UUID.fromString(n.get("eventId").asText());
        String user = n.get("userId").asText();
        if (isAdmitted(eventId, UUID.fromString(user))) return;
        Long order = redis.opsForValue().increment(seq(eventId));
        redis.opsForZSet().addIfAbsent(queue(eventId), user, order == null ? 0 : order);
    }

    /** Every second: admit the next batch, bounded by how many shoppers may be in the booking flow at once. */
    @Scheduled(fixedDelay = 1000)
    void admit() {
        try {
            Boolean leader = redis.opsForValue().setIfAbsent("wr:admit-lock", "1", Duration.ofMillis(900));
            if (!Boolean.TRUE.equals(leader)) return;
            Set<String> events = redis.opsForSet().members(ACTIVE);
            if (events == null) return;
            long now = System.currentTimeMillis();
            for (String e : events) {
                UUID eventId = UUID.fromString(e);
                redis.opsForZSet().removeRangeByScore(admitted(eventId), 0, now);
                Long inside = redis.opsForZSet().zCard(admitted(eventId));
                long room = props.admissionCapacity() - (inside == null ? 0 : inside);
                long n = Math.min(props.admissionBatch(), room);
                if (n <= 0) continue;
                Set<ZSetOperations.TypedTuple<String>> next = redis.opsForZSet().popMin(queue(eventId), n);
                if (next == null) continue;
                for (var t : next) {
                    String user = t.getValue();
                    redis.opsForZSet().add(admitted(eventId), user, now + props.admissionTtlSeconds() * 1000L);
                    redis.opsForSet().remove(joined(eventId), user);
                }
                if (!next.isEmpty()) log.info("Admitted {} users for event {}", next.size(), eventId);
            }
        } catch (Exception ex) {
            log.warn("admission tick failed: {}", ex.toString());
        }
    }
}
