package com.ticketing.service;

import com.ticketing.common.ApiException;
import com.ticketing.common.Rows;
import com.ticketing.config.AppProps;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Time-limited seat holds.
 *  - Correctness: seat rows are locked with SELECT ... FOR UPDATE SKIP LOCKED inside one transaction, so two
 *    requests can never claim the same seat. Contended seats fail fast instead of queueing on locks.
 *  - Timers: expiry times live in a Redis sorted set; a sweeper releases due holds. A slower DB scan is the safety net.
 */
@Service
public class HoldService {
    private static final Logger log = LoggerFactory.getLogger(HoldService.class);
    private static final String EXPIRY_ZSET = "holds:expiry";

    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate named;
    private final TransactionTemplate tx;
    private final StringRedisTemplate redis;
    private final OutboxService outbox;
    private final EventService events;
    private final WaitingRoomService waitingRoom;
    private final SeatMapService seatMap;
    private final AppProps props;
    private long lastDbScan = 0;

    public HoldService(JdbcTemplate jdbc, NamedParameterJdbcTemplate named, TransactionTemplate tx,
                       StringRedisTemplate redis, OutboxService outbox, EventService events,
                       WaitingRoomService waitingRoom, SeatMapService seatMap, AppProps props) {
        this.jdbc = jdbc;
        this.named = named;
        this.tx = tx;
        this.redis = redis;
        this.outbox = outbox;
        this.events = events;
        this.waitingRoom = waitingRoom;
        this.seatMap = seatMap;
        this.props = props;
    }

    public Map<String, Object> create(UUID userId, UUID eventId, List<UUID> seatIdsIn) {
        List<UUID> seatIds = seatIdsIn.stream().distinct().toList();
        if (seatIds.isEmpty() || seatIds.size() > props.maxSeatsPerHold()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Choose between 1 and " + props.maxSeatsPerHold() + " seats");
        }
        Map<String, Object> ev = events.requireOnSale(eventId);
        if (Boolean.TRUE.equals(ev.get("waiting_room")) && !waitingRoom.isAdmitted(eventId, userId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_ADMITTED",
                    "Join the waiting room first - you have not been admitted yet");
        }
        UUID holdId = UUID.randomUUID();
        try {
            tx.executeWithoutResult(s -> doCreate(holdId, userId, eventId, seatIds));
        } catch (DuplicateKeyException e) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_HAS_HOLD",
                    "You already have an active hold for this event. Release it first.");
        }
        try {
            redis.opsForZSet().add(EXPIRY_ZSET, holdId.toString(),
                    System.currentTimeMillis() + props.holdTtlSeconds() * 1000L);
        } catch (Exception ignored) {
            // DB scan fallback will still expire it
        }
        seatMap.evict(eventId);
        return get(holdId, userId);
    }

    private void doCreate(UUID holdId, UUID userId, UUID eventId, List<UUID> seatIds) {
        // release any of this user's holds that already timed out but have not been swept yet
        List<UUID> stale = jdbc.queryForList(
                "select id from holds where user_id = ? and event_id = ? and status = 'ACTIVE' and expires_at <= now()",
                UUID.class, userId, eventId);
        for (UUID h : stale) release(h, "EXPIRED", List.of("ACTIVE"), true);

        List<Map<String, Object>> rows = named.queryForList("""
                select id, price_cents, status, coalesce(hold_expires_at < now(), false) as expired
                from seats where event_id = :e and id in (:ids)
                order by id for update skip locked
                """, new MapSqlParameterSource("e", eventId).addValue("ids", seatIds));

        Set<UUID> ok = new HashSet<>();
        int total = 0;
        for (Map<String, Object> r : rows) {
            String st = (String) r.get("status");
            boolean free = "AVAILABLE".equals(st) || ("HELD".equals(st) && Boolean.TRUE.equals(r.get("expired")));
            if (free) {
                ok.add((UUID) r.get("id"));
                total += (Integer) r.get("price_cents");
            }
        }
        if (ok.size() != seatIds.size()) {
            List<UUID> bad = new ArrayList<>(seatIds);
            bad.removeAll(ok);
            throw new ApiException(HttpStatus.CONFLICT, "SEATS_UNAVAILABLE",
                    "Some of those seats were just taken", Map.of("seatIds", bad));
        }

        jdbc.update("""
                insert into holds(id, user_id, event_id, status, seat_count, total_cents, expires_at)
                values (?,?,?,'ACTIVE',?,?, now() + (? * interval '1 second'))
                """, holdId, userId, eventId, seatIds.size(), total, props.holdTtlSeconds());
        named.update("""
                update seats set status = 'HELD', hold_id = :h,
                       hold_expires_at = (select expires_at from holds where id = :h)
                where id in (:ids)
                """, new MapSqlParameterSource("h", holdId).addValue("ids", seatIds));

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("holdId", holdId);
        data.put("userId", userId);
        data.put("seatIds", seatIds);
        data.put("status", "HELD");
        data.put("totalCents", total);
        outbox.add("HOLD", holdId, eventId, "SeatsHeld", data);
    }

    public Map<String, Object> get(UUID holdId, UUID userId) {
        List<Map<String, Object>> h = jdbc.queryForList("""
                select id, event_id, user_id, status, seat_count, total_cents, expires_at,
                       greatest(0, extract(epoch from (expires_at - now())))::int as seconds_left
                from holds where id = ?
                """, holdId);
        if (h.isEmpty() || !userId.equals(h.get(0).get("user_id")))
            throw new ApiException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "Hold not found");
        Map<String, Object> out = Rows.camel(h.get(0));
        out.remove("userId");
        out.put("seats", Rows.camel(jdbc.queryForList("""
                select s.id, s.section, s.row_label, s.seat_number, s.price_cents from seats s
                where s.hold_id = ? or s.id in (select seat_id from tickets t join bookings b on b.id = t.booking_id where b.hold_id = ?)
                order by s.row_label, s.seat_number
                """, holdId, holdId)));
        return out;
    }

    public Map<String, Object> active(UUID userId, UUID eventId) {
        List<UUID> ids = jdbc.queryForList(
                "select id from holds where user_id = ? and event_id = ? and status = 'ACTIVE' and expires_at > now()",
                UUID.class, userId, eventId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("hold", ids.isEmpty() ? null : get(ids.get(0), userId));
        return out;
    }

    public void userRelease(UUID holdId, UUID userId) {
        Map<String, Object> h = get(holdId, userId); // ownership check
        UUID eventId = (UUID) h.get("eventId");
        boolean released = Boolean.TRUE.equals(tx.execute(s -> release(holdId, "RELEASED", List.of("ACTIVE"), false) != null));
        if (!released) throw new ApiException(HttpStatus.CONFLICT, "HOLD_NOT_ACTIVE", "This hold can no longer be released");
        afterRelease(holdId, eventId);
    }

    /**
     * Moves a hold to a terminal state and frees its seats. Must run inside a transaction.
     * @return the event id, or null if the hold was not in an allowed state.
     */
    public UUID release(UUID holdId, String newStatus, List<String> allowedFrom, boolean requireExpired) {
        String sql = "update holds set status = :ns where id = :id and status in (:from)"
                + (requireExpired ? " and expires_at <= now()" : "") + " returning event_id, user_id";
        List<Map<String, Object>> r = named.queryForList(sql, new MapSqlParameterSource("ns", newStatus)
                .addValue("id", holdId).addValue("from", allowedFrom));
        if (r.isEmpty()) return null;
        UUID eventId = (UUID) r.get(0).get("event_id");
        UUID userId = (UUID) r.get(0).get("user_id");
        List<UUID> seatIds = named.queryForList("""
                update seats set status = 'AVAILABLE', hold_id = null, hold_expires_at = null
                where hold_id = :id and status = 'HELD' returning id
                """, new MapSqlParameterSource("id", holdId), UUID.class);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("holdId", holdId);
        data.put("userId", userId);
        data.put("seatIds", seatIds);
        data.put("status", "AVAILABLE");
        data.put("reason", newStatus);
        outbox.add("HOLD", holdId, eventId, "EXPIRED".equals(newStatus) ? "HoldExpired" : "SeatsReleased", data);
        return eventId;
    }

    /** Cache/timer cleanup after a release transaction committed. */
    public void afterRelease(UUID holdId, UUID eventId) {
        try {
            redis.opsForZSet().remove(EXPIRY_ZSET, holdId.toString());
        } catch (Exception ignored) {
        }
        seatMap.evict(eventId);
    }

    /** Background worker: expires due holds. Redis ZSET gives O(log n) lookups; DB scan every 30s is the safety net. */
    @Scheduled(fixedDelay = 1000)
    void sweep() {
        try {
            Set<String> due = redis.opsForZSet().rangeByScore(EXPIRY_ZSET, 0, System.currentTimeMillis(), 0, 200);
            if (due != null) {
                for (String id : due) expireOne(UUID.fromString(id));
            }
            long now = System.currentTimeMillis();
            if (now - lastDbScan > 30_000) {
                lastDbScan = now;
                List<UUID> ids = jdbc.queryForList(
                        "select id from holds where status = 'ACTIVE' and expires_at <= now() order by expires_at limit 500", UUID.class);
                for (UUID id : ids) expireOne(id);
            }
        } catch (Exception e) {
            log.warn("hold sweeper failed: {}", e.toString());
        }
    }

    private void expireOne(UUID holdId) {
        UUID eventId = tx.execute(s -> release(holdId, "EXPIRED", List.of("ACTIVE"), true));
        if (eventId != null) {
            afterRelease(holdId, eventId);
            return;
        }
        // not released: either already finished (drop timer) or Redis fired a few ms early (keep timer)
        String st = jdbc.queryForList("select status from holds where id = ?", String.class, holdId).stream().findFirst().orElse(null);
        if (st == null || !"ACTIVE".equals(st)) redis.opsForZSet().remove(EXPIRY_ZSET, holdId.toString());
    }

    public Duration ttl() {
        return Duration.ofSeconds(props.holdTtlSeconds());
    }
}
