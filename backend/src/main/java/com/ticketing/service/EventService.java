package com.ticketing.service;

import com.ticketing.common.ApiException;
import com.ticketing.common.Rows;
import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class EventService {
    private static final String LIST_SQL = """
            select e.id, e.name, e.venue, e.description, e.starts_at, e.waiting_room, e.status, e.organiser_id,
                   count(s.id) as total_seats,
                   count(s.id) filter (where s.status = 'AVAILABLE' or (s.status = 'HELD' and s.hold_expires_at < now())) as available_seats,
                   min(s.price_cents) as min_price_cents,
                   max(s.price_cents) as max_price_cents
            from events e left join seats s on s.event_id = e.id
            %s
            group by e.id order by e.starts_at, e.created_at
            """;

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;

    public EventService(JdbcTemplate jdbc, TransactionTemplate tx) {
        this.jdbc = jdbc;
        this.tx = tx;
    }

    public record CreateEvent(String name, String venue, String description, OffsetDateTime startsAt,
                              int rows, int seatsPerRow, int priceCents, boolean waitingRoom) {}

    public UUID create(UUID organiserId, CreateEvent r) {
        if (r.rows() < 1 || r.rows() > 26) throw bad("rows must be between 1 and 26");
        if (r.seatsPerRow() < 1 || r.seatsPerRow() > 60) throw bad("seatsPerRow must be between 1 and 60");
        if (r.priceCents() < 0) throw bad("priceCents must be >= 0");
        if (r.name() == null || r.name().isBlank() || r.venue() == null || r.venue().isBlank())
            throw bad("name and venue are required");
        UUID eventId = UUID.randomUUID();
        tx.executeWithoutResult(s -> {
            jdbc.update("insert into events(id, organiser_id, name, venue, description, starts_at, waiting_room) values (?,?,?,?,?,?,?)",
                    eventId, organiserId, r.name().trim(), r.venue().trim(), r.description(),
                    Timestamp.from(r.startsAt().toInstant()), r.waitingRoom());
            List<Object[]> batch = new ArrayList<>();
            int premiumRows = Math.max(1, r.rows() / 3);
            for (int i = 0; i < r.rows(); i++) {
                String label = String.valueOf((char) ('A' + i));
                boolean premium = i < premiumRows;
                int price = premium ? r.priceCents() * 3 / 2 : r.priceCents();
                for (int n = 1; n <= r.seatsPerRow(); n++) {
                    batch.add(new Object[]{UUID.randomUUID(), eventId, premium ? "Premium" : "Standard", label, n, price});
                }
            }
            jdbc.batchUpdate("insert into seats(id, event_id, section, row_label, seat_number, price_cents) values (?,?,?,?,?,?)", batch);
        });
        return eventId;
    }

    public List<Map<String, Object>> listAll() {
        return Rows.camel(jdbc.queryForList(LIST_SQL.formatted("")));
    }

    public List<Map<String, Object>> listByOrganiser(UUID organiserId) {
        return Rows.camel(jdbc.queryForList(LIST_SQL.formatted("where e.organiser_id = ?"), organiserId));
    }

    public Map<String, Object> get(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList(LIST_SQL.formatted("where e.id = ?"), id);
        if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Event not found");
        return Rows.camel(rows.get(0));
    }

    public Map<String, Object> requireOnSale(UUID id) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "select id, organiser_id, name, waiting_room, status from events where id = ?", id);
        if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Event not found");
        if (!"ON_SALE".equals(rows.get(0).get("status")))
            throw new ApiException(HttpStatus.CONFLICT, "EVENT_NOT_ON_SALE", "Event is not on sale");
        return rows.get(0);
    }

    public UUID organiserOf(UUID eventId) {
        List<UUID> r = jdbc.queryForList("select organiser_id from events where id = ?", UUID.class, eventId);
        if (r.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "EVENT_NOT_FOUND", "Event not found");
        return r.get(0);
    }

    private static ApiException bad(String m) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", m);
    }
}
