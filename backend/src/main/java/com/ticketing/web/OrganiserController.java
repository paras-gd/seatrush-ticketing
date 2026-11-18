package com.ticketing.web;

import com.ticketing.common.ApiException;
import com.ticketing.common.Rows;
import com.ticketing.config.security.UserPrincipal;
import com.ticketing.service.EventService;
import com.ticketing.service.SseHub;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/organiser")
public class OrganiserController {
    public record CreateEventReq(@NotBlank String name, @NotBlank String venue, String description,
                                 @NotNull OffsetDateTime startsAt, int rows, int seatsPerRow, int priceCents,
                                 boolean waitingRoom) {}

    public record CheckInReq(@NotBlank String code) {}

    private final EventService events;
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final SseHub sse;
    private final com.ticketing.service.CheckInService checkIns;

    public OrganiserController(EventService events, JdbcTemplate jdbc, StringRedisTemplate redis, SseHub sse,
                               com.ticketing.service.CheckInService checkIns) {
        this.events = events;
        this.jdbc = jdbc;
        this.redis = redis;
        this.sse = sse;
        this.checkIns = checkIns;
    }

    /** Door scanner: body {code} is the QR content ("TICKET:XXXX") or the bare code. */
    @PostMapping("/checkin")
    public Map<String, Object> checkIn(@Valid @RequestBody CheckInReq r, @AuthenticationPrincipal UserPrincipal me) {
        return checkIns.checkIn(me, r.code());
    }

    @PostMapping("/events")
    public Map<String, Object> create(@Valid @RequestBody CreateEventReq r, @AuthenticationPrincipal UserPrincipal me) {
        UUID id = events.create(me.id(), new EventService.CreateEvent(r.name(), r.venue(), r.description(),
                r.startsAt(), r.rows(), r.seatsPerRow(), r.priceCents(), r.waitingRoom()));
        return events.get(id);
    }

    @GetMapping("/events")
    public List<Map<String, Object>> mine(@AuthenticationPrincipal UserPrincipal me) {
        return events.listByOrganiser(me.id());
    }

    @GetMapping("/events/{id}/stream")
    public SseEmitter stream(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) {
        requireOwner(id, me);
        return sse.subscribe(SseHub.Kind.DASHBOARD, id);
    }

    @GetMapping("/events/{id}/dashboard")
    public Map<String, Object> dashboard(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) {
        requireOwner(id, me);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("event", events.get(id));

        Map<String, Object> seats = Rows.camel(jdbc.queryForMap("""
                select count(*) as total,
                       count(*) filter (where status = 'SOLD') as sold,
                       count(*) filter (where status = 'HELD' and hold_expires_at >= now()) as held,
                       count(*) filter (where status = 'AVAILABLE' or (status = 'HELD' and hold_expires_at < now())) as available
                from seats where event_id = ?
                """, id));
        out.put("seats", seats);

        out.put("sales", Rows.camel(jdbc.queryForMap("""
                select coalesce(sum(total_cents) filter (where status = 'CONFIRMED'), 0) as revenue_cents,
                       count(*) filter (where status = 'CONFIRMED') as bookings,
                       count(*) filter (where status = 'FAILED') as failed_bookings
                from bookings where event_id = ?
                """, id)));

        out.put("salesByMinute", Rows.camel(jdbc.queryForList("""
                select date_trunc('minute', b.created_at) as minute,
                       sum(t.cnt)::int as tickets, sum(b.total_cents)::bigint as revenue_cents
                from bookings b join (select booking_id, count(*) cnt from tickets group by booking_id) t on t.booking_id = b.id
                where b.event_id = ? and b.status = 'CONFIRMED' and b.created_at > now() - interval '30 minutes'
                group by date_trunc('minute', b.created_at) order by date_trunc('minute', b.created_at)
                """, id)));

        out.put("recentBookings", Rows.camel(jdbc.queryForList("""
                select b.id, b.status, b.total_cents, b.created_at, u.name as buyer,
                       (select count(*) from tickets t where t.booking_id = b.id) as tickets
                from bookings b join users u on u.id = b.user_id
                where b.event_id = ? and b.status <> 'PENDING' order by b.created_at desc limit 10
                """, id)));

        out.put("checkIn", Rows.camel(jdbc.queryForMap(
                "select count(*) as total, count(used_at) as checked_in from tickets where event_id = ?", id)));

        Map<Object, Object> raw = redis.opsForHash().entries("stats:" + id);
        Map<String, Object> live = new LinkedHashMap<>();
        for (String k : List.of("holdsCreated", "holdsExpired", "failedPayments"))
            live.put(k, Long.parseLong(String.valueOf(raw.getOrDefault(k, "0"))));
        out.put("live", live);

        Long queue = redis.opsForZSet().zCard("wr:queue:" + id);
        Long admitted = redis.opsForZSet().zCard("wr:admitted:" + id);
        out.put("waitingRoom", Map.of("queued", queue == null ? 0 : queue, "admitted", admitted == null ? 0 : admitted));
        return out;
    }

    private void requireOwner(UUID eventId, UserPrincipal me) {
        if (!me.isAdmin() && !me.id().equals(events.organiserOf(eventId)))
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_OWNER", "You do not own this event");
    }
}
