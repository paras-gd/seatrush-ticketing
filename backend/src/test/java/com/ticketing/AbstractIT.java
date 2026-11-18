package com.ticketing;

import com.ticketing.service.AuthService;
import com.ticketing.service.CheckoutService;
import com.ticketing.service.EventService;
import com.ticketing.service.HoldService;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.ActiveProfiles;

/** Base for integration tests: real PostgreSQL + Redis (from docker compose), Kafka mocked out. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
public abstract class AbstractIT {
    @MockBean protected KafkaTemplate<String, String> kafka;
    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected AuthService auth;
    @Autowired protected EventService events;
    @Autowired protected HoldService holds;
    @Autowired protected CheckoutService checkout;
    @Autowired protected StringRedisTemplate redis;
    @LocalServerPort protected int port;

    protected UUID newUser() {
        return idOf(auth.create("u" + UUID.randomUUID() + "@test.com", "password123", "Tester", "USER"));
    }

    protected UUID newEvent(boolean waitingRoom, int rows, int cols) {
        UUID org = idOf(auth.create("o" + UUID.randomUUID() + "@test.com", "password123", "Org", "ORGANISER"));
        return events.create(org, new EventService.CreateEvent("Test " + UUID.randomUUID(), "Test venue", "d",
                OffsetDateTime.now().plusDays(3), rows, cols, 1000, waitingRoom));
    }

    protected List<UUID> seatIds(UUID eventId) {
        return jdbc.queryForList("select id from seats where event_id = ? order by row_label, seat_number", UUID.class, eventId);
    }

    protected static UUID idOf(Map<String, Object> authResponse) {
        return (UUID) ((Map<?, ?>) authResponse.get("user")).get("id");
    }

    /** Runs the action once per item, all threads released at the same instant. Rethrows unexpected errors. */
    protected <T> void runConcurrently(List<T> items, int threads, Consumer<T> action) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> fs = new ArrayList<>();
        for (T item : items) {
            fs.add(pool.submit(() -> {
                go.await();
                action.accept(item);
                return null;
            }));
        }
        go.countDown();
        for (Future<?> f : fs) f.get();
        pool.shutdown();
    }

    protected long count(String sql, Object... args) {
        Long n = jdbc.queryForObject(sql, Long.class, args);
        return n == null ? 0 : n;
    }
}
