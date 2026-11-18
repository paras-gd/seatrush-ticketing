package com.ticketing.config.security;

import com.ticketing.config.AppProps;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

@Service
public class JwtService {
    private final SecretKey key;
    private final Duration ttl;

    public JwtService(AppProps props) {
        if (props.jwtSecret().startsWith("change-me")) {
            org.slf4j.LoggerFactory.getLogger(JwtService.class).warn(
                    "SECURITY WARNING: using the default JWT secret. Set JWT_SECRET to a long random value before deploying.");
        }
        this.key = Keys.hmacShaKeyFor(props.jwtSecret().getBytes(StandardCharsets.UTF_8));
        this.ttl = Duration.ofMinutes(props.jwtTtlMinutes());
    }

    public String issue(UUID id, String email, String role) {
        Instant now = Instant.now();
        return Jwts.builder()
                .subject(id.toString())
                .claim("email", email)
                .claim("role", role)
                .issuedAt(Date.from(now))
                .expiration(Date.from(now.plus(ttl)))
                .signWith(key)
                .compact();
    }

    public Optional<UserPrincipal> parse(String token) {
        try {
            Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
            return Optional.of(new UserPrincipal(UUID.fromString(c.getSubject()),
                    c.get("email", String.class), c.get("role", String.class)));
        } catch (Exception e) {
            return Optional.empty();
        }
    }
}
