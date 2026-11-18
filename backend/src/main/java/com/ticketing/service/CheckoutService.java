package com.ticketing.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.common.ApiException;
import com.ticketing.common.Rows;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Checkout saga (orchestrated):
 *   1. reserve   - lock the hold, create a PENDING booking
 *   2. pay       - call the (simulated) payment service outside any DB transaction
 *   3. issue     - mark seats SOLD and issue tickets            (success path)
 *      compensate - release the seats, mark booking FAILED      (payment failed)
 * The whole thing is wrapped in an idempotency-key check so retries and double clicks can never book twice.
 */
@Service
public class CheckoutService {
    private static final Logger log = LoggerFactory.getLogger(CheckoutService.class);

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final HoldService holds;
    private final PaymentService payments;
    private final OutboxService outbox;
    private final SeatMapService seatMap;
    private final WaitingRoomService waitingRoom;
    private final ObjectMapper om;

    public CheckoutService(JdbcTemplate jdbc, TransactionTemplate tx, HoldService holds, PaymentService payments,
                           OutboxService outbox, SeatMapService seatMap, WaitingRoomService waitingRoom, ObjectMapper om) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.holds = holds;
        this.payments = payments;
        this.outbox = outbox;
        this.seatMap = seatMap;
        this.waitingRoom = waitingRoom;
        this.om = om;
    }

    public Map<String, Object> checkout(UUID userId, UUID holdId, String idemKey, String paymentToken) {
        if (idemKey == null || idemKey.isBlank() || idemKey.length() > 100)
            throw new ApiException(HttpStatus.BAD_REQUEST, "BAD_IDEMPOTENCY_KEY", "Idempotency-Key header is required (max 100 chars)");
        String hash = holdId.toString();

        int inserted = jdbc.update("""
                insert into idempotency_keys(key, user_id, request_hash, status) values (?,?,?, 'IN_PROGRESS')
                on conflict do nothing
                """, idemKey, userId, hash);
        if (inserted == 0) {
            Map<String, Object> row = jdbc.queryForList(
                    "select request_hash, status, response from idempotency_keys where key = ? and user_id = ?",
                    idemKey, userId).get(0);
            if (!hash.equals(row.get("request_hash")))
                throw new ApiException(HttpStatus.UNPROCESSABLE_ENTITY, "KEY_REUSED", "Idempotency-Key was already used for a different request");
            if ("COMPLETED".equals(row.get("status"))) {
                Map<String, Object> replay = parse((String) row.get("response"));
                replay.put("replayed", true);
                return replay;
            }
            throw new ApiException(HttpStatus.CONFLICT, "REQUEST_IN_PROGRESS", "This checkout is already being processed");
        }

        Map<String, Object> result;
        try {
            result = runSaga(userId, holdId, paymentToken);
        } catch (ApiException e) {
            // validation failure before any side effect: free the key so the client can retry
            jdbc.update("delete from idempotency_keys where key = ? and user_id = ?", idemKey, userId);
            throw e;
        }
        jdbc.update("update idempotency_keys set status = 'COMPLETED', response = ? where key = ? and user_id = ?",
                write(result), idemKey, userId);
        return result;
    }

    private Map<String, Object> runSaga(UUID userId, UUID holdId, String token) {
        // ---- step 1: reserve
        record Reserved(UUID bookingId, UUID eventId, int total) {}
        Reserved r = tx.execute(s -> {
            List<Map<String, Object>> rows = jdbc.queryForList("""
                    select user_id, event_id, status, seat_count, total_cents, expires_at <= now() as expired
                    from holds where id = ? for update
                    """, holdId);
            if (rows.isEmpty() || !userId.equals(rows.get(0).get("user_id")))
                throw new ApiException(HttpStatus.NOT_FOUND, "HOLD_NOT_FOUND", "Hold not found");
            Map<String, Object> h = rows.get(0);
            if (!"ACTIVE".equals(h.get("status")))
                throw new ApiException(HttpStatus.CONFLICT, "HOLD_NOT_ACTIVE", "This hold is no longer active");
            if (Boolean.TRUE.equals(h.get("expired")))
                throw new ApiException(HttpStatus.CONFLICT, "HOLD_EXPIRED", "Your hold has expired - please pick seats again");
            Integer held = jdbc.queryForObject("select count(*) from seats where hold_id = ? and status = 'HELD'", Integer.class, holdId);
            if (held == null || !held.equals(h.get("seat_count")))
                throw new ApiException(HttpStatus.CONFLICT, "HOLD_INVALID", "Seats are no longer held for you");
            UUID eventId = (UUID) h.get("event_id");
            int total = (Integer) h.get("total_cents");
            UUID bookingId = UUID.randomUUID();
            jdbc.update("update holds set status = 'CHECKOUT' where id = ?", holdId);
            jdbc.update("insert into bookings(id, hold_id, user_id, event_id, status, total_cents) values (?,?,?,?, 'PENDING', ?)",
                    bookingId, holdId, userId, eventId, total);
            outbox.add("BOOKING", bookingId, eventId, "BookingCreated",
                    Map.of("bookingId", bookingId, "userId", userId, "holdId", holdId, "totalCents", total));
            return new Reserved(bookingId, eventId, total);
        });

        // ---- step 2: pay (no DB transaction open, no row locks held)
        PaymentService.Result pay;
        try {
            pay = payments.charge(r.bookingId(), r.total(), token);
        } catch (Exception e) {
            log.error("payment call crashed for booking {}", r.bookingId(), e);
            pay = new PaymentService.Result(false, null, "PAYMENT_ERROR");
        }

        // ---- step 3: issue tickets, or compensate
        if (pay.success()) {
            try {
                Map<String, Object> out = tx.execute(s -> issueTickets(r.bookingId(), holdId, userId, r.eventId(), r.total()));
                finish(holdId, r.eventId(), userId);
                return out;
            } catch (Exception e) {
                log.error("ticket issuance failed for booking {}; compensating", r.bookingId(), e);
                try {
                    payments.refund(r.bookingId());
                } catch (Exception re) {
                    log.error("REFUND FAILED for booking {} - needs manual refund", r.bookingId(), re);
                }
                return compensate(r.bookingId(), holdId, userId, r.eventId(), "TICKET_ISSUE_FAILED_REFUNDED");
            }
        }
        return compensate(r.bookingId(), holdId, userId, r.eventId(), pay.reason());
    }

    private Map<String, Object> issueTickets(UUID bookingId, UUID holdId, UUID userId, UUID eventId, int total) {
        jdbc.queryForList("select id from holds where id = ? for update", holdId);
        List<UUID> seatIds = jdbc.queryForList(
                "update seats set status = 'SOLD', hold_expires_at = null where hold_id = ? and status = 'HELD' returning id",
                UUID.class, holdId);
        Integer expected = jdbc.queryForObject("select seat_count from holds where id = ?", Integer.class, holdId);
        if (expected == null || seatIds.size() != expected)
            throw new IllegalStateException("held seat count mismatch: " + seatIds.size() + " vs " + expected);

        List<Object[]> batch = new ArrayList<>();
        List<UUID> ticketIds = new ArrayList<>();
        for (UUID seatId : seatIds) {
            UUID tid = UUID.randomUUID();
            ticketIds.add(tid);
            batch.add(new Object[]{tid, bookingId, seatId, eventId, userId,
                    "TKT-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16).toUpperCase()});
        }
        jdbc.batchUpdate("insert into tickets(id, booking_id, seat_id, event_id, user_id, code) values (?,?,?,?,?,?)", batch);
        jdbc.update("update holds set status = 'CONFIRMED' where id = ?", holdId);
        jdbc.update("update bookings set status = 'CONFIRMED', updated_at = now() where id = ?", bookingId);

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("bookingId", bookingId);
        data.put("userId", userId);
        data.put("seatIds", seatIds);
        data.put("ticketIds", ticketIds);
        data.put("status", "SOLD");
        data.put("totalCents", total);
        outbox.add("BOOKING", bookingId, eventId, "BookingConfirmed", data);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bookingId", bookingId);
        out.put("status", "CONFIRMED");
        out.put("totalCents", total);
        out.put("tickets", Rows.camel(jdbc.queryForList("""
                select t.id, t.code, s.row_label, s.seat_number, s.section
                from tickets t join seats s on s.id = t.seat_id where t.booking_id = ? order by s.row_label, s.seat_number
                """, bookingId)));
        return out;
    }

    private Map<String, Object> compensate(UUID bookingId, UUID holdId, UUID userId, UUID eventId, String reason) {
        tx.executeWithoutResult(s -> {
            holds.release(holdId, "RELEASED", List.of("ACTIVE", "CHECKOUT"), false);
            jdbc.update("update bookings set status = 'FAILED', failure_reason = ?, updated_at = now() where id = ?", reason, bookingId);
            outbox.add("BOOKING", bookingId, eventId, "PaymentFailed",
                    Map.of("bookingId", bookingId, "userId", userId, "reason", String.valueOf(reason)));
        });
        holds.afterRelease(holdId, eventId);
        waitingRoom.release(eventId, userId);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("bookingId", bookingId);
        out.put("status", "FAILED");
        out.put("reason", reason);
        return out;
    }

    private void finish(UUID holdId, UUID eventId, UUID userId) {
        holds.afterRelease(holdId, eventId);
        waitingRoom.release(eventId, userId);
    }

    private Map<String, Object> parse(String json) {
        try {
            return om.readValue(json, new TypeReference<LinkedHashMap<String, Object>>() {});
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private String write(Object o) {
        try {
            return om.writeValueAsString(o);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
