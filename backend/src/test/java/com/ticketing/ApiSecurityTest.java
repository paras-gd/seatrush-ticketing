package com.ticketing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

/** End-to-end through the real HTTP stack: security rules, validation, error format. */
class ApiSecurityTest extends AbstractIT {
    @Autowired TestRestTemplate http;

    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};

    private HttpEntity<Object> req(Object body, String token, String... extraHeaders) {
        HttpHeaders h = new HttpHeaders();
        if (token != null) h.setBearerAuth(token);
        for (int i = 0; i + 1 < extraHeaders.length; i += 2) h.add(extraHeaders[i], extraHeaders[i + 1]);
        return new HttpEntity<>(body, h);
    }

    private ResponseEntity<Map<String, Object>> call(HttpMethod m, String path, Object body, String token, String... headers) {
        return http.exchange(path, m, req(body, token, headers), MAP);
    }

    private String register(String role) {
        var r = call(HttpMethod.POST, "/api/auth/register",
                Map.of("email", "w" + UUID.randomUUID() + "@t.com", "password", "password123", "name", "Web", "role", role), null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
        return (String) r.getBody().get("token");
    }

    @Test
    void publicEventListNeedsNoLogin() {
        assertThat(http.exchange("/api/events", HttpMethod.GET, req(null, null), String.class).getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void holdingSeatsRequiresLogin() {
        var r = call(HttpMethod.POST, "/api/holds", Map.of("eventId", UUID.randomUUID(), "seatIds", List.of(UUID.randomUUID())), null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void garbageTokenIsRejected() {
        assertThat(call(HttpMethod.GET, "/api/bookings", null, "not.a.jwt").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void duplicateEmailAndWrongPassword() {
        String email = "dup" + UUID.randomUUID() + "@t.com";
        Map<String, String> body = Map.of("email", email, "password", "password123", "name", "D");
        assertThat(call(HttpMethod.POST, "/api/auth/register", body, null).getStatusCode()).isEqualTo(HttpStatus.OK);
        var again = call(HttpMethod.POST, "/api/auth/register", body, null);
        assertThat(again.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(again.getBody().get("error")).isEqualTo("EMAIL_TAKEN");
        var bad = call(HttpMethod.POST, "/api/auth/login", Map.of("email", email, "password", "wrong-password"), null);
        assertThat(bad.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void validationErrorsAreReadable() {
        var r = call(HttpMethod.POST, "/api/auth/register", Map.of("email", "not-an-email", "password", "x", "name", "N"), null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(r.getBody().get("error")).isEqualTo("VALIDATION_ERROR");
    }

    @Test
    void fansCannotUseOrganiserOrAdminEndpoints() {
        String fan = register("USER");
        assertThat(call(HttpMethod.GET, "/api/organiser/events", null, fan).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(call(HttpMethod.GET, "/api/admin/audit", null, fan).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void checkoutWithoutIdempotencyKeyIsRejected() {
        String fan = register("USER");
        var r = call(HttpMethod.POST, "/api/checkout", Map.of("holdId", UUID.randomUUID()), fan);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void organiserCanCreateEvent_andOnlyTheOwnerSeesItsDashboard() {
        String org = register("ORGANISER");
        var created = call(HttpMethod.POST, "/api/organiser/events", Map.of(
                "name", "Web test show", "venue", "Hall", "startsAt", OffsetDateTime.now().plusDays(2).toString(),
                "rows", 2, "seatsPerRow", 3, "priceCents", 2000, "waitingRoom", false), org);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(created.getBody().get("totalSeats")).isEqualTo(6);
        String id = (String) created.getBody().get("id");

        assertThat(call(HttpMethod.GET, "/api/organiser/events/" + id + "/dashboard", null, org).getStatusCode()).isEqualTo(HttpStatus.OK);
        String otherOrganiser = register("ORGANISER");
        assertThat(call(HttpMethod.GET, "/api/organiser/events/" + id + "/dashboard", null, otherOrganiser).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void fullHttpBookingFlow_holdPayAndSeeTicket() {
        String org = register("ORGANISER");
        String id = (String) call(HttpMethod.POST, "/api/organiser/events", Map.of(
                "name", "Flow show", "venue", "Hall", "startsAt", OffsetDateTime.now().plusDays(2).toString(),
                "rows", 1, "seatsPerRow", 4, "priceCents", 1000, "waitingRoom", false), org).getBody().get("id");
        String fan = register("USER");

        ResponseEntity<List<Map<String, Object>>> seats = http.exchange("/api/events/" + id + "/seats", HttpMethod.GET,
                req(null, null), new ParameterizedTypeReference<>() {});
        String seatId = (String) seats.getBody().get(0).get("id");

        var hold = call(HttpMethod.POST, "/api/holds", Map.of("eventId", id, "seatIds", List.of(seatId)), fan);
        assertThat(hold.getStatusCode()).isEqualTo(HttpStatus.OK);

        var paid = call(HttpMethod.POST, "/api/checkout", Map.of("holdId", hold.getBody().get("id"), "paymentToken", "tok_visa"),
                fan, "Idempotency-Key", UUID.randomUUID().toString());
        assertThat(paid.getBody().get("status")).isEqualTo("CONFIRMED");

        ResponseEntity<List<Map<String, Object>>> mine = http.exchange("/api/bookings", HttpMethod.GET,
                req(null, fan), new ParameterizedTypeReference<>() {});
        assertThat(mine.getBody()).hasSize(1);
        String ticketId = (String) ((List<Map<String, Object>>) mine.getBody().get(0).get("tickets")).get(0).get("id");

        ResponseEntity<byte[]> qr = http.exchange("/api/tickets/" + ticketId + "/qr", HttpMethod.GET, req(null, fan), byte[].class);
        assertThat(qr.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(qr.getBody()).isNotEmpty();
        // PNG magic number
        assertThat(qr.getBody()[1]).isEqualTo((byte) 'P');

        // another user cannot fetch my ticket's QR
        String stranger = register("USER");
        assertThat(http.exchange("/api/tickets/" + ticketId + "/qr", HttpMethod.GET, req(null, stranger), byte[].class)
                .getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }
}
