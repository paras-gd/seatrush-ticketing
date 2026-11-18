package com.ticketing.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.common.Rows;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/** Seat map reads are cached briefly in Redis so a flood of viewers does not hit PostgreSQL. */
@Service
public class SeatMapService {
    private static final Duration TTL = Duration.ofSeconds(2);
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final ObjectMapper om;

    public SeatMapService(JdbcTemplate jdbc, StringRedisTemplate redis, ObjectMapper om) {
        this.jdbc = jdbc;
        this.redis = redis;
        this.om = om;
    }

    public List<Map<String, Object>> get(UUID eventId) {
        String key = "seatmap:" + eventId;
        try {
            String cached = redis.opsForValue().get(key);
            if (cached != null) return om.readValue(cached, new TypeReference<>() {});
        } catch (Exception ignored) {
            // cache is best-effort
        }
        List<Map<String, Object>> seats = Rows.camel(jdbc.queryForList("""
                select id, section, row_label, seat_number, price_cents,
                       case when status = 'HELD' and hold_expires_at < now() then 'AVAILABLE' else status end as status
                from seats where event_id = ? order by row_label, seat_number
                """, eventId));
        try {
            redis.opsForValue().set(key, om.writeValueAsString(seats), TTL);
        } catch (Exception ignored) {
        }
        return seats;
    }

    public void evict(UUID eventId) {
        try {
            redis.delete("seatmap:" + eventId);
        } catch (Exception ignored) {
        }
    }
}
