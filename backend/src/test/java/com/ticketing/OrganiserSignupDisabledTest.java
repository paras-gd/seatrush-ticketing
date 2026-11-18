package com.ticketing;

import static org.assertj.core.api.Assertions.assertThat;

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
import org.springframework.test.context.TestPropertySource;

/** Production-like setting: nobody can self-register as an organiser; admins create them. */
@TestPropertySource(properties = "app.allow-organiser-signup=false")
class OrganiserSignupDisabledTest extends AbstractIT {
    @Autowired TestRestTemplate http;
    private static final ParameterizedTypeReference<Map<String, Object>> MAP = new ParameterizedTypeReference<>() {};

    private ResponseEntity<Map<String, Object>> call(HttpMethod m, String path, Object body, String token) {
        HttpHeaders h = new HttpHeaders();
        if (token != null) h.setBearerAuth(token);
        return http.exchange(path, m, new HttpEntity<>(body, h), MAP);
    }

    private String login(String email, String password) {
        return (String) call(HttpMethod.POST, "/api/auth/login", Map.of("email", email, "password", password), null).getBody().get("token");
    }

    @Test
    void selfRegisteringAsOrganiserIsRefused_andConfigSaysSo() {
        var r = call(HttpMethod.POST, "/api/auth/register",
                Map.of("email", "o" + UUID.randomUUID() + "@t.com", "password", "password123", "name", "Sneaky", "role", "ORGANISER"), null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(r.getBody().get("error")).isEqualTo("ORGANISER_SIGNUP_DISABLED");
        assertThat(call(HttpMethod.GET, "/api/auth/config", null, null).getBody().get("organiserSignup")).isEqualTo(false);
    }

    @Test
    void plainFanSignupStillWorks() {
        var r = call(HttpMethod.POST, "/api/auth/register",
                Map.of("email", "f" + UUID.randomUUID() + "@t.com", "password", "password123", "name", "Fan"), null);
        assertThat(r.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void adminCreatesOrganiser_whoThenCanUseOrganiserApi() {
        String adminEmail = "adm" + UUID.randomUUID() + "@t.com";
        auth.create(adminEmail, "password123", "Admin", "ADMIN");
        String adminToken = login(adminEmail, "password123");

        String orgEmail = "neworg" + UUID.randomUUID() + "@t.com";
        var created = call(HttpMethod.POST, "/api/admin/organisers",
                Map.of("email", orgEmail, "password", "password123", "name", "New Org"), adminToken);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(created.getBody().get("role")).isEqualTo("ORGANISER");

        String orgToken = login(orgEmail, "password123");
        assertThat(http.exchange("/api/organiser/events", HttpMethod.GET, new HttpEntity<>(null, bearer(orgToken)), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        // but an organiser is not an admin
        assertThat(call(HttpMethod.POST, "/api/admin/organisers",
                Map.of("email", "x" + UUID.randomUUID() + "@t.com", "password", "password123", "name", "X"), orgToken).getStatusCode())
                .isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void adminCanSeeUsersAndAudit_fansCannot() {
        String adminEmail = "adm" + UUID.randomUUID() + "@t.com";
        auth.create(adminEmail, "password123", "Admin", "ADMIN");
        String adminToken = login(adminEmail, "password123");
        assertThat(http.exchange("/api/admin/users", HttpMethod.GET, new HttpEntity<>(null, bearer(adminToken)), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(http.exchange("/api/admin/audit", HttpMethod.GET, new HttpEntity<>(null, bearer(adminToken)), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.OK);

        String fanEmail = "fan" + UUID.randomUUID() + "@t.com";
        auth.create(fanEmail, "password123", "Fan", "USER");
        assertThat(http.exchange("/api/admin/users", HttpMethod.GET, new HttpEntity<>(null, bearer(login(fanEmail, "password123"))), String.class)
                .getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private HttpHeaders bearer(String t) {
        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth(t);
        return h;
    }
}
