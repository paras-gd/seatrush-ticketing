package com.ticketing.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.ticketing.AbstractIT;
import com.ticketing.common.ApiException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

// lives in com.ticketing.service so it can call the package-private scheduled workers directly
class HoldExpiryAndWaitingRoomTest extends AbstractIT {
    @Autowired HoldService holdService;
    @Autowired WaitingRoomService waitingRoom;

    private void waitUntil(java.util.function.BooleanSupplier c) throws Exception {
        for (int i = 0; i < 60 && !c.getAsBoolean(); i++) Thread.sleep(100);
    }

    @Test
    void sweeperExpiresDueHold_freesSeatsAndEmitsEvent() {
        UUID ev = newEvent(false, 1, 3);
        UUID user = newUser();
        UUID seat = seatIds(ev).get(0);
        UUID hold = (UUID) holds.create(user, ev, List.of(seat)).get("id");

        // make it overdue and schedule it in the Redis timer set, as if its TTL had elapsed
        jdbc.update("update holds set expires_at = now() - interval '1 second' where id = ?", hold);
        redis.opsForZSet().add("holds:expiry", hold.toString(), 0);
        holdService.sweep();

        assertThat(jdbc.queryForObject("select status from holds where id = ?", String.class, hold)).isEqualTo("EXPIRED");
        assertThat(jdbc.queryForObject("select status from seats where id = ?", String.class, seat)).isEqualTo("AVAILABLE");
        assertThat(count("select count(*) from outbox where event_id = ? and event_type = 'HoldExpired'", ev)).isEqualTo(1);
        assertThat(redis.opsForZSet().score("holds:expiry", hold.toString())).isNull();
    }

    @Test
    void overdueSeatCanBeTakenByAnotherUserBeforeSweeperRuns() {
        UUID ev = newEvent(false, 1, 3);
        UUID seat = seatIds(ev).get(0);
        UUID first = (UUID) holds.create(newUser(), ev, List.of(seat)).get("id");
        jdbc.update("update holds set expires_at = now() - interval '1 second' where id = ?", first);
        jdbc.update("update seats set hold_expires_at = now() - interval '1 second' where id = ?", seat);

        UUID second = (UUID) holds.create(newUser(), ev, List.of(seat)).get("id");

        assertThat(jdbc.queryForObject("select hold_id from seats where id = ?", UUID.class, seat)).isEqualTo(second);
    }

    @Test
    void expiredHoldCannotBeCheckedOut() {
        UUID ev = newEvent(false, 1, 3);
        UUID user = newUser();
        UUID hold = (UUID) holds.create(user, ev, List.of(seatIds(ev).get(0))).get("id");
        jdbc.update("update holds set expires_at = now() - interval '1 second' where id = ?", hold);

        ApiException e = assertThrows(ApiException.class, () -> checkout.checkout(user, hold, "k-" + UUID.randomUUID(), "tok_visa"));
        assertThat(e.code()).isEqualTo("HOLD_EXPIRED");
        assertThat(count("select count(*) from tickets where event_id = ?", ev)).isZero();
    }

    @Test
    void userCanReleaseOwnHold_butNotSomeoneElses() {
        UUID ev = newEvent(false, 1, 3);
        UUID user = newUser();
        UUID seat = seatIds(ev).get(0);
        UUID hold = (UUID) holds.create(user, ev, List.of(seat)).get("id");

        assertThrows(ApiException.class, () -> holds.userRelease(hold, newUser()));
        holds.userRelease(hold, user);

        assertThat(jdbc.queryForObject("select status from seats where id = ?", String.class, seat)).isEqualTo("AVAILABLE");
        assertThat(jdbc.queryForObject("select status from holds where id = ?", String.class, hold)).isEqualTo("RELEASED");
    }

    @Test
    void waitingRoom_blocksHoldsUntilAdmitted_thenFreesSlotOnLeave() throws Exception {
        UUID ev = newEvent(true, 1, 4);
        UUID a = newUser();
        UUID seat = seatIds(ev).get(0);

        // not admitted -> refused
        ApiException denied = assertThrows(ApiException.class, () -> holds.create(a, ev, List.of(seat)));
        assertThat(denied.code()).isEqualTo("NOT_ADMITTED");

        // join (Kafka is mocked, so feed the message to the consumer ourselves, as the topic would)
        assertThat(waitingRoom.join(ev, a).get("state")).isEqualTo("WAITING");
        waitingRoom.onJoin("{\"eventId\":\"" + ev + "\",\"userId\":\"" + a + "\"}");
        waitUntil(() -> {
            waitingRoom.admit();
            return waitingRoom.isAdmitted(ev, a);
        });
        assertThat(waitingRoom.isAdmitted(ev, a)).isTrue();
        assertThat(waitingRoom.status(ev, a).get("state")).isEqualTo("ADMITTED");

        // admitted -> can hold
        assertThat(holds.create(a, ev, List.of(seat)).get("status")).isEqualTo("ACTIVE");

        // leaving frees the slot and the status resets
        waitingRoom.leave(ev, a);
        assertThat(waitingRoom.isAdmitted(ev, a)).isFalse();
        assertThat(waitingRoom.status(ev, a).get("state")).isEqualTo("NOT_IN_QUEUE");
    }
}
