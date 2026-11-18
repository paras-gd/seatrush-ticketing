package com.ticketing.config;

import com.ticketing.service.AuthService;
import com.ticketing.service.CheckoutService;
import com.ticketing.service.EventService;
import com.ticketing.service.HoldService;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** Creates demo accounts and a few events on first start so the UI is not empty. */
@Component
public class DemoDataSeeder implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(DemoDataSeeder.class);
    private final JdbcTemplate jdbc;
    private final AuthService auth;
    private final EventService events;
    private final HoldService holds;
    private final CheckoutService checkout;
    private final AppProps props;

    public DemoDataSeeder(JdbcTemplate jdbc, AuthService auth, EventService events, HoldService holds,
                          CheckoutService checkout, AppProps props) {
        this.props = props;
        this.jdbc = jdbc;
        this.auth = auth;
        this.events = events;
        this.holds = holds;
        this.checkout = checkout;
    }

    private static UUID idOf(Map<String, Object> r) {
        return (UUID) ((Map<?, ?>) r.get("user")).get("id");
    }

    @Override
    public void run(ApplicationArguments args) {
        if (!props.seedDemoData()) return;
        Integer n = jdbc.queryForObject("select count(*) from users", Integer.class);
        if (n != null && n > 0) return;
        String pw = props.demoPassword();
        auth.create("admin@demo.com", pw, "Admin", "ADMIN");
        UUID orgId = idOf(auth.create("organiser@demo.com", pw, "Olivia Organiser", "ORGANISER"));
        auth.create("user@demo.com", pw, "Uma User", "USER");
        UUID buyer = idOf(auth.create("buyer@demo.com", pw, "Bob Buyer", "USER"));
        OffsetDateTime now = OffsetDateTime.now();

        events.create(orgId, new EventService.CreateEvent("Neon Nights Live", "Aurora Arena, Mumbai",
                "An electric night of synthwave and light shows.", now.plusDays(14), 10, 12, 4500, false));
        events.create(orgId, new EventService.CreateEvent("Championship Final", "National Stadium, Delhi",
                "The final everyone wants a seat for. Uses the virtual waiting room.", now.plusDays(30), 12, 16, 9000, true));
        events.create(orgId, new EventService.CreateEvent("Indie Comedy Night", "The Laugh Loft, Bengaluru",
                "Small room, big laughs.", now.plusDays(7), 6, 10, 1800, false));

        // a genuinely sold-out show, bought through the normal hold + checkout flow
        UUID gala = events.create(orgId, new EventService.CreateEvent("Sold-Out Gala", "Grand Hall, Pune",
                "Every seat is gone - a demo of the sold-out state.", now.plusDays(3), 2, 3, 12000, false));
        List<UUID> seats = jdbc.queryForList("select id from seats where event_id = ?", UUID.class, gala);
        UUID hold = (UUID) holds.create(buyer, gala, seats).get("id");
        checkout.checkout(buyer, hold, "seed-" + UUID.randomUUID(), "tok_visa");

        log.info("Seeded demo data. Accounts: admin@demo.com / organiser@demo.com / user@demo.com / buyer@demo.com (password from DEMO_PASSWORD)");
    }
}
