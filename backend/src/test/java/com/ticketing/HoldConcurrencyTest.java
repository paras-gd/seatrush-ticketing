package com.ticketing;

import static org.assertj.core.api.Assertions.assertThat;

import com.ticketing.common.ApiException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class HoldConcurrencyTest extends AbstractIT {

    @Test
    void hundredUsersFightForOneSeat_exactlyOneWins() throws Exception {
        UUID ev = newEvent(false, 1, 1);
        UUID seat = seatIds(ev).get(0);
        List<UUID> users = IntStream.range(0, 100).mapToObj(i -> newUser()).toList();

        AtomicInteger won = new AtomicInteger(), lost = new AtomicInteger(), other = new AtomicInteger();
        runConcurrently(users, 50, u -> {
            try {
                holds.create(u, ev, List.of(seat));
                won.incrementAndGet();
            } catch (ApiException e) {
                (e.code().equals("SEATS_UNAVAILABLE") ? lost : other).incrementAndGet();
            }
        });

        assertThat(won.get()).isEqualTo(1);
        assertThat(lost.get()).isEqualTo(99);
        assertThat(other.get()).isZero();
        assertThat(count("select count(*) from holds where event_id = ? and status = 'ACTIVE'", ev)).isEqualTo(1);
        assertThat(count("select count(*) from seats where event_id = ? and status = 'HELD'", ev)).isEqualTo(1);
    }

    @Test
    void overlappingMultiSeatHolds_neverShareASeat() throws Exception {
        UUID ev = newEvent(false, 2, 10); // 20 seats
        List<UUID> seats = seatIds(ev);
        List<UUID> users = IntStream.range(0, 120).mapToObj(i -> newUser()).toList();

        runConcurrently(users, 40, u -> {
            ThreadLocalRandom r = ThreadLocalRandom.current();
            UUID a = seats.get(r.nextInt(seats.size()));
            UUID b = seats.get(r.nextInt(seats.size()));
            try {
                holds.create(u, ev, List.of(a, b));
            } catch (ApiException ignored) {
                // conflicts are expected
            }
        });

        // every ACTIVE hold owns exactly the seats it claims, and no seat is owned twice
        assertThat(count("""
                select count(*) from holds h where h.event_id = ? and h.status = 'ACTIVE'
                and h.seat_count <> (select count(*) from seats s where s.hold_id = h.id and s.status = 'HELD')
                """, ev)).isZero();
        long heldSeats = count("select count(*) from seats where event_id = ? and status = 'HELD'", ev);
        long claimed = count("select coalesce(sum(seat_count), 0) from holds where event_id = ? and status = 'ACTIVE'", ev);
        assertThat(heldSeats).isEqualTo(claimed);
        assertThat(heldSeats).isBetween(1L, 20L);
    }

    @Test
    void sameUserCannotHoldTwiceOnOneEvent() {
        UUID ev = newEvent(false, 1, 4);
        List<UUID> seats = seatIds(ev);
        UUID u = newUser();
        holds.create(u, ev, List.of(seats.get(0)));
        try {
            holds.create(u, ev, List.of(seats.get(1)));
            org.junit.jupiter.api.Assertions.fail("second hold should have been rejected");
        } catch (ApiException e) {
            assertThat(e.code()).isEqualTo("ALREADY_HAS_HOLD");
        }
    }

    @Test
    void tooManySeatsIsRejected() {
        UUID ev = newEvent(false, 2, 10);
        List<UUID> seven = seatIds(ev).subList(0, 7);
        try {
            holds.create(newUser(), ev, seven);
            org.junit.jupiter.api.Assertions.fail("should reject more than max seats");
        } catch (ApiException e) {
            assertThat(e.code()).isEqualTo("VALIDATION_ERROR");
        }
    }
}
