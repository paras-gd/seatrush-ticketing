package com.ticketing.service;

import com.ticketing.common.ApiException;
import com.ticketing.config.AppProps;
import com.ticketing.config.security.JwtService;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthService {
    private final JdbcTemplate jdbc;
    private final PasswordEncoder encoder;
    private final JwtService jwt;

    private final AppProps props;

    public AuthService(JdbcTemplate jdbc, PasswordEncoder encoder, JwtService jwt, AppProps props) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.jwt = jwt;
        this.props = props;
    }

    public Map<String, Object> register(String email, String password, String name, String role) {
        boolean wantsOrganiser = "ORGANISER".equalsIgnoreCase(role);
        if (wantsOrganiser && !props.allowOrganiserSignup()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "ORGANISER_SIGNUP_DISABLED",
                    "Organiser accounts are created by an administrator");
        }
        String r = wantsOrganiser ? "ORGANISER" : "USER";
        return create(email, password, name, r);
    }

    /** Used by the seeder to create any role, including ADMIN. */
    public Map<String, Object> create(String email, String password, String name, String role) {
        UUID id = UUID.randomUUID();
        String e = email.trim().toLowerCase();
        try {
            jdbc.update("insert into users(id,email,password_hash,name,role) values (?,?,?,?,?)",
                    id, e, encoder.encode(password), name.trim(), role);
        } catch (DuplicateKeyException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "That email is already registered");
        }
        return response(id, e, name.trim(), role);
    }

    public Map<String, Object> login(String email, String password) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select id, email, name, role, password_hash from users where email = ?", email.trim().toLowerCase());
        if (rows.isEmpty() || !encoder.matches(password, (String) rows.get(0).get("password_hash"))) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Wrong email or password");
        }
        Map<String, Object> u = rows.get(0);
        return response((UUID) u.get("id"), (String) u.get("email"), (String) u.get("name"), (String) u.get("role"));
    }

    public Map<String, Object> me(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList("select id, email, name, role from users where id = ?", id);
        if (rows.isEmpty()) throw new ApiException(HttpStatus.UNAUTHORIZED, "UNKNOWN_USER", "User not found");
        return rows.get(0);
    }

    private Map<String, Object> response(UUID id, String email, String name, String role) {
        Map<String, Object> user = new LinkedHashMap<>();
        user.put("id", id);
        user.put("email", email);
        user.put("name", name);
        user.put("role", role);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("token", jwt.issue(id, email, role));
        out.put("user", user);
        return out;
    }
}
