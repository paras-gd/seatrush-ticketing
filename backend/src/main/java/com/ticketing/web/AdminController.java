package com.ticketing.web;

import com.ticketing.common.Rows;
import com.ticketing.service.AuthService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Admin-only user management (the audit trail endpoint lives in BookingController). */
@RestController
@RequestMapping("/api/admin")
public class AdminController {
    public record OrganiserReq(@Email @NotBlank String email, @NotBlank @Size(min = 6, max = 100) String password,
                               @NotBlank @Size(max = 100) String name) {}

    private final AuthService auth;
    private final JdbcTemplate jdbc;

    public AdminController(AuthService auth, JdbcTemplate jdbc) {
        this.auth = auth;
        this.jdbc = jdbc;
    }

    @PostMapping("/organisers")
    public Object createOrganiser(@Valid @RequestBody OrganiserReq r) {
        return auth.create(r.email(), r.password(), r.name(), "ORGANISER").get("user");
    }

    @GetMapping("/users")
    public List<Map<String, Object>> users() {
        return Rows.camel(jdbc.queryForList(
                "select id, email, name, role, created_at from users order by created_at desc limit 200"));
    }
}
