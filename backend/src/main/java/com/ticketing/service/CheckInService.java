package com.ticketing.service;

import com.ticketing.common.ApiException;
import com.ticketing.config.security.UserPrincipal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/** Door check-in: scanning a ticket's QR code marks it used, exactly once. */
@Service
public class CheckInService {
    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final OutboxService outbox;

    public CheckInService(JdbcTemplate jdbc, TransactionTemplate tx, OutboxService outbox) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.outbox = outbox;
    }

    public Map<String, Object> checkIn(UserPrincipal who, String rawCode) {
        String code = rawCode == null ? "" : rawCode.trim();
        if (code.startsWith("TICKET:")) code = code.substring("TICKET:".length());
        if (code.isEmpty()) throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Ticket code is required");

        List<Map<String, Object>> rows = jdbc.queryForList("""
                select t.id, t.event_id, e.organiser_id, e.name as event_name,
                       s.row_label, s.seat_number, s.section, u.name as holder
                from tickets t
                join events e on e.id = t.event_id
                join seats s on s.id = t.seat_id
                join users u on u.id = t.user_id
                where t.code = ?
                """, code);
        if (rows.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "TICKET_NOT_FOUND", "No ticket with that code");
        Map<String, Object> t = rows.get(0);
        if (!who.isAdmin() && !who.id().equals(t.get("organiser_id")))
            throw new ApiException(HttpStatus.FORBIDDEN, "NOT_OWNER", "This ticket belongs to another organiser's event");

        UUID ticketId = (UUID) t.get("id");
        UUID eventId = (UUID) t.get("event_id");
        boolean first = Boolean.TRUE.equals(tx.execute(s -> {
            // single atomic statement: only the first scan can flip used_at from NULL
            int n = jdbc.update("update tickets set used_at = now() where id = ? and used_at is null", ticketId);
            if (n == 1) {
                outbox.add("TICKET", ticketId, eventId, "TicketCheckedIn",
                        Map.of("ticketId", ticketId, "checkedInBy", who.id()));
            }
            return n == 1;
        }));
        if (!first) {
            java.sql.Timestamp usedAt = jdbc.queryForObject("select used_at from tickets where id = ?", java.sql.Timestamp.class, ticketId);
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_USED", "This ticket was already checked in",
                    Map.of("usedAt", usedAt == null ? "" : usedAt.toInstant().toString()));
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("valid", true);
        out.put("event", t.get("event_name"));
        out.put("seat", t.get("row_label") + String.valueOf(t.get("seat_number")));
        out.put("section", t.get("section"));
        out.put("holder", t.get("holder"));
        return out;
    }
}
