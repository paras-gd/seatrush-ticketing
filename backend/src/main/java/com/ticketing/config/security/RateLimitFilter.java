package com.ticketing.config.security;

import com.ticketing.config.AppProps;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Duration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/** Fixed-window per-minute rate limiter backed by Redis. Fails open if Redis is unavailable. */
public class RateLimitFilter extends OncePerRequestFilter {
    private final StringRedisTemplate redis;
    private final AppProps props;

    public RateLimitFilter(StringRedisTemplate redis, AppProps props) {
        this.redis = redis;
        this.props = props;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String uri = req.getRequestURI();
        return !uri.startsWith("/api/") || uri.endsWith("/stream");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        String uri = req.getRequestURI();
        boolean authEndpoint = uri.startsWith("/api/auth/");
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        String who = (!authEndpoint && a != null && a.getPrincipal() instanceof UserPrincipal p)
                ? "u:" + p.id() : "ip:" + req.getRemoteAddr();
        int limit = authEndpoint ? props.rateLimitAuthPerMinute() : props.rateLimitPerMinute();
        try {
            String key = "rl:" + (authEndpoint ? "auth:" : "api:") + who + ":" + (System.currentTimeMillis() / 60000);
            Long n = redis.opsForValue().increment(key);
            if (n != null && n == 1L) redis.expire(key, Duration.ofSeconds(70));
            if (n != null && n > limit) {
                res.setStatus(429);
                res.setContentType("application/json");
                res.getWriter().write("{\"error\":\"RATE_LIMITED\",\"message\":\"Too many requests\"}");
                return;
            }
        } catch (Exception ignored) {
            // fail open
        }
        chain.doFilter(req, res);
    }
}
