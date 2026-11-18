package com.ticketing.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ticketing.AbstractIT;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Feeds real outbox rows to the Kafka consumers, the way the broker would, including redelivery. */
class EventConsumersTest extends AbstractIT {
    @Autowired EventConsumers consumers;
    @Autowired ObjectMapper om;

    private List<String> envelopes(UUID eventId) throws Exception {
        List<String> out = new java.util.ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "select id, aggregate_id, event_id, event_type, payload from outbox where event_id = ? order by id", eventId)) {
            ObjectNode env = om.createObjectNode();
            env.put("id", ((Number) r.get("id")).longValue());
            env.put("type", (String) r.get("event_type"));
            env.put("aggregateId", r.get("aggregate_id").toString());
            env.put("eventId", r.get("event_id").toString());
            env.put("occurredAt", "2026-01-01T00:00:00Z");
            env.set("data", om.readTree((String) r.get("payload")));
            out.add(om.writeValueAsString(env));
        }
        return out;
    }

    @Test
    void auditNotificationsAndDashboard_areIdempotentUnderRedelivery() throws Exception {
        UUID ev = newEvent(false, 1, 5);
        UUID user = newUser();
        List<UUID> seats = seatIds(ev).subList(0, 2);
        UUID hold = (UUID) holds.create(user, ev, seats).get("id");
        checkout.checkout(user, hold, "k-" + UUID.randomUUID(), "tok_visa");

        List<String> msgs = envelopes(ev);
        assertThat(msgs).hasSize(3); // SeatsHeld, BookingCreated, BookingConfirmed

        for (int delivery = 0; delivery < 3; delivery++) { // at-least-once: same messages arrive 3 times
            for (String m : msgs) {
                consumers.audit(m);
                consumers.notifications(m);
                consumers.dashboard(m);
            }
        }

        assertThat(count("select count(*) from audit_log where event_id = ?", ev)).isEqualTo(3);
        assertThat(count("select count(*) from notifications where user_id = ?", user)).isEqualTo(1);
        assertThat(jdbc.queryForObject("select subject from notifications where user_id = ?", String.class, user))
                .startsWith("Booking confirmed");

        Map<Object, Object> stats = redis.opsForHash().entries("stats:" + ev);
        assertThat(stats.get("ticketsSold")).isEqualTo("2");
        assertThat(stats.get("bookings")).isEqualTo("1");
        assertThat(stats.get("revenueCents")).isEqualTo("3000"); // 2 seats x 1500 (single row is "Premium", 1.5x of 1000)
        assertThat(stats.get("holdsCreated")).isEqualTo("1");
    }

    @Test
    void paymentFailure_createsNotificationAndCounter() throws Exception {
        UUID ev = newEvent(false, 1, 3);
        UUID user = newUser();
        UUID hold = (UUID) holds.create(user, ev, seatIds(ev).subList(0, 1)).get("id");
        checkout.checkout(user, hold, "k-" + UUID.randomUUID(), "tok_fail");

        for (String m : envelopes(ev)) {
            consumers.notifications(m);
            consumers.dashboard(m);
        }

        assertThat(jdbc.queryForList("select subject from notifications where user_id = ?", String.class, user))
                .contains("Payment failed");
        assertThat(redis.opsForHash().get("stats:" + ev, "failedPayments")).isEqualTo("1");
    }
}
