package com.ticketing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.ticketing.common.ApiException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class CheckoutSagaTest extends AbstractIT {

    private UUID holdFor(UUID user, UUID ev, int n) {
        List<UUID> seats = seatIds(ev).subList(0, n);
        return (UUID) holds.create(user, ev, seats).get("id");
    }

    private long outboxCount(UUID ev, String type) {
        return count("select count(*) from outbox where event_id = ? and event_type = ?", ev, type);
    }

    @Test
    void happyPath_issuesTicketsMarksSeatsSoldAndWritesOutbox() {
        UUID ev = newEvent(false, 1, 5);
        UUID user = newUser();
        UUID hold = holdFor(user, ev, 2);

        Map<String, Object> r = checkout.checkout(user, hold, "k-" + UUID.randomUUID(), "tok_visa");

        assertThat(r.get("status")).isEqualTo("CONFIRMED");
        assertThat((List<?>) r.get("tickets")).hasSize(2);
        assertThat(count("select count(*) from seats where event_id = ? and status = 'SOLD'", ev)).isEqualTo(2);
        assertThat(count("select count(*) from tickets where event_id = ?", ev)).isEqualTo(2);
        assertThat(count("select count(*) from holds where id = ? and status = 'CONFIRMED'", hold)).isEqualTo(1);
        assertThat(outboxCount(ev, "SeatsHeld")).isEqualTo(1);
        assertThat(outboxCount(ev, "BookingCreated")).isEqualTo(1);
        assertThat(outboxCount(ev, "BookingConfirmed")).isEqualTo(1);
    }

    @Test
    void declinedCard_compensatesByReleasingSeats() {
        UUID ev = newEvent(false, 1, 5);
        UUID user = newUser();
        UUID hold = holdFor(user, ev, 2);

        Map<String, Object> r = checkout.checkout(user, hold, "k-" + UUID.randomUUID(), "tok_fail");

        assertThat(r.get("status")).isEqualTo("FAILED");
        assertThat(r.get("reason")).isEqualTo("CARD_DECLINED");
        assertThat(count("select count(*) from seats where event_id = ? and status = 'AVAILABLE'", ev)).isEqualTo(5);
        assertThat(count("select count(*) from tickets where event_id = ?", ev)).isZero();
        assertThat(count("select count(*) from bookings where event_id = ? and status = 'FAILED'", ev)).isEqualTo(1);
        assertThat(outboxCount(ev, "PaymentFailed")).isEqualTo(1);
        assertThat(outboxCount(ev, "SeatsReleased")).isEqualTo(1);
        // and the freed seats can be bought by someone else
        UUID other = newUser();
        UUID hold2 = holdFor(other, ev, 2);
        assertThat(checkout.checkout(other, hold2, "k-" + UUID.randomUUID(), "tok_visa").get("status")).isEqualTo("CONFIRMED");
    }

    @Test
    void retryWithSameKey_replaysResultWithoutBookingTwice() {
        UUID ev = newEvent(false, 1, 5);
        UUID user = newUser();
        UUID hold = holdFor(user, ev, 1);
        String key = "k-" + UUID.randomUUID();

        Map<String, Object> first = checkout.checkout(user, hold, key, "tok_visa");
        Map<String, Object> second = checkout.checkout(user, hold, key, "tok_visa");

        assertThat(String.valueOf(second.get("bookingId"))).isEqualTo(String.valueOf(first.get("bookingId")));
        assertThat(second.get("replayed")).isEqualTo(true);
        assertThat(count("select count(*) from bookings where event_id = ?", ev)).isEqualTo(1);
        assertThat(count("select count(*) from payments p join bookings b on b.id = p.booking_id where b.event_id = ?", ev)).isEqualTo(1);
        assertThat(count("select count(*) from tickets where event_id = ?", ev)).isEqualTo(1);
    }

    @Test
    void sameKeyForDifferentHold_isRejected() {
        UUID ev = newEvent(false, 1, 5);
        UUID user = newUser();
        UUID hold = holdFor(user, ev, 1);
        String key = "k-" + UUID.randomUUID();
        checkout.checkout(user, hold, key, "tok_visa");

        ApiException e = assertThrows(ApiException.class, () -> checkout.checkout(user, UUID.randomUUID(), key, "tok_visa"));
        assertThat(e.code()).isEqualTo("KEY_REUSED");
    }

    @Test
    void doubleClick_twoSimultaneousRequests_bookOnce() throws Exception {
        UUID ev = newEvent(false, 1, 5);
        UUID user = newUser();
        UUID hold = holdFor(user, ev, 2);
        String key = "k-" + UUID.randomUUID();

        List<Object> results = Collections.synchronizedList(new ArrayList<>());
        runConcurrently(List.of(1, 2, 3, 4), 4, i -> {
            try {
                results.add("BOOKING:" + checkout.checkout(user, hold, key, "tok_visa").get("bookingId"));
            } catch (ApiException e) {
                results.add("ERR:" + e.code()); // REQUEST_IN_PROGRESS is acceptable for the loser
            }
        });

        long distinctBookings = results.stream().filter(o -> o.toString().startsWith("BOOKING:")).distinct().count();
        assertThat(distinctBookings).isEqualTo(1);
        assertThat(results.stream().filter(o -> o.toString().startsWith("ERR:")).allMatch("ERR:REQUEST_IN_PROGRESS"::equals)).isTrue();
        assertThat(count("select count(*) from bookings where event_id = ?", ev)).isEqualTo(1);
        assertThat(count("select count(*) from tickets where event_id = ?", ev)).isEqualTo(2);
    }

    @Test
    void cannotCheckOutSomeoneElsesHold() {
        UUID ev = newEvent(false, 1, 5);
        UUID owner = newUser();
        UUID hold = holdFor(owner, ev, 1);
        ApiException e = assertThrows(ApiException.class,
                () -> checkout.checkout(newUser(), hold, "k-" + UUID.randomUUID(), "tok_visa"));
        assertThat(e.code()).isEqualTo("HOLD_NOT_FOUND");
    }

    @Test
    void databaseItselfRefusesASecondTicketForTheSameSeat() {
        UUID ev = newEvent(false, 1, 3);
        UUID user = newUser();
        UUID hold = holdFor(user, ev, 1);
        checkout.checkout(user, hold, "k-" + UUID.randomUUID(), "tok_visa");
        UUID sold = jdbc.queryForObject("select seat_id from tickets where event_id = ?", UUID.class, ev);
        UUID booking = jdbc.queryForObject("select id from bookings where event_id = ?", UUID.class, ev);

        // even a buggy code path inserting directly cannot create a duplicate
        assertThrows(org.springframework.dao.DuplicateKeyException.class, () ->
                jdbc.update("insert into tickets(id, booking_id, seat_id, event_id, user_id, code) values (?,?,?,?,?,?)",
                        UUID.randomUUID(), booking, sold, ev, user, "DUP-" + UUID.randomUUID()));
    }
}
