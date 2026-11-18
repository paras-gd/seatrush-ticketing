package com.ticketing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.ticketing.common.ApiException;
import com.ticketing.config.security.UserPrincipal;
import com.ticketing.service.CheckInService;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class CheckInTest extends AbstractIT {
    @Autowired CheckInService checkIns;

    private record Sold(UUID eventId, UserPrincipal organiser, String code) {}

    private Sold soldTicket() {
        UUID ev = newEvent(false, 1, 3);
        UUID buyer = newUser();
        UUID hold = (UUID) holds.create(buyer, ev, seatIds(ev).subList(0, 1)).get("id");
        checkout.checkout(buyer, hold, "k-" + UUID.randomUUID(), "tok_visa");
        UUID orgId = jdbc.queryForObject("select organiser_id from events where id = ?", UUID.class, ev);
        String code = jdbc.queryForObject("select code from tickets where event_id = ?", String.class, ev);
        return new Sold(ev, new UserPrincipal(orgId, "o@t.com", "ORGANISER"), code);
    }

    @Test
    void validTicketChecksInOnce_thenIsRejectedAsUsed() {
        Sold s = soldTicket();

        var ok = checkIns.checkIn(s.organiser(), s.code());
        assertThat(ok.get("valid")).isEqualTo(true);
        assertThat(ok.get("seat")).isEqualTo("A1");

        ApiException again = assertThrows(ApiException.class, () -> checkIns.checkIn(s.organiser(), s.code()));
        assertThat(again.code()).isEqualTo("ALREADY_USED");
        assertThat(count("select count(*) from tickets where event_id = ? and used_at is not null", s.eventId())).isEqualTo(1);
        assertThat(count("select count(*) from outbox where event_id = ? and event_type = 'TicketCheckedIn'", s.eventId())).isEqualTo(1);
    }

    @Test
    void qrContentWithPrefixIsAccepted() {
        Sold s = soldTicket();
        assertThat(checkIns.checkIn(s.organiser(), "TICKET:" + s.code()).get("valid")).isEqualTo(true);
    }

    @Test
    void unknownCodeIsNotFound() {
        Sold s = soldTicket();
        ApiException e = assertThrows(ApiException.class, () -> checkIns.checkIn(s.organiser(), "TKT-DOESNOTEXIST"));
        assertThat(e.code()).isEqualTo("TICKET_NOT_FOUND");
    }

    @Test
    void anotherOrganiserCannotCheckInYourTicket_butAdminCan() {
        Sold s = soldTicket();
        UserPrincipal stranger = new UserPrincipal(UUID.randomUUID(), "x@t.com", "ORGANISER");
        ApiException e = assertThrows(ApiException.class, () -> checkIns.checkIn(stranger, s.code()));
        assertThat(e.code()).isEqualTo("NOT_OWNER");
        assertThat(count("select count(*) from tickets where event_id = ? and used_at is not null", s.eventId())).isZero();

        UserPrincipal admin = new UserPrincipal(UUID.randomUUID(), "a@t.com", "ADMIN");
        assertThat(checkIns.checkIn(admin, s.code()).get("valid")).isEqualTo(true);
    }

    @Test
    void tenSimultaneousScansOfOneTicket_exactlyOneSucceeds() throws Exception {
        Sold s = soldTicket();
        AtomicInteger ok = new AtomicInteger(), used = new AtomicInteger();
        runConcurrently(List.of(1, 2, 3, 4, 5, 6, 7, 8, 9, 10), 10, i -> {
            try {
                checkIns.checkIn(s.organiser(), s.code());
                ok.incrementAndGet();
            } catch (ApiException e) {
                if (e.code().equals("ALREADY_USED")) used.incrementAndGet();
            }
        });
        assertThat(ok.get()).isEqualTo(1);
        assertThat(used.get()).isEqualTo(9);
    }
}
