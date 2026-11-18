package com.ticketing.web;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.ticketing.common.ApiException;
import com.ticketing.common.Rows;
import com.ticketing.config.security.UserPrincipal;
import com.ticketing.service.CheckoutService;
import com.ticketing.service.HoldService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api")
public class BookingController {
    public record HoldReq(@NotNull UUID eventId, @NotEmpty List<UUID> seatIds) {}

    public record CheckoutReq(@NotNull UUID holdId, String paymentToken) {}

    private final HoldService holds;
    private final CheckoutService checkout;
    private final JdbcTemplate jdbc;

    public BookingController(HoldService holds, CheckoutService checkout, JdbcTemplate jdbc) {
        this.holds = holds;
        this.checkout = checkout;
        this.jdbc = jdbc;
    }

    // ---- holds
    @PostMapping("/holds")
    public Map<String, Object> hold(@Valid @RequestBody HoldReq r, @AuthenticationPrincipal UserPrincipal me) {
        return holds.create(me.id(), r.eventId(), r.seatIds());
    }

    @GetMapping("/holds/active")
    public Map<String, Object> active(@RequestParam UUID eventId, @AuthenticationPrincipal UserPrincipal me) {
        return holds.active(me.id(), eventId);
    }

    @GetMapping("/holds/{id}")
    public Map<String, Object> getHold(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) {
        return holds.get(id, me.id());
    }

    @DeleteMapping("/holds/{id}")
    public Map<String, Object> release(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) {
        holds.userRelease(id, me.id());
        return Map.of("released", true);
    }

    // ---- checkout
    @PostMapping("/checkout")
    public Map<String, Object> checkout(@Valid @RequestBody CheckoutReq r,
                                        @RequestHeader("Idempotency-Key") String key,
                                        @AuthenticationPrincipal UserPrincipal me) {
        return checkout.checkout(me.id(), r.holdId(), key, r.paymentToken());
    }

    // ---- my bookings / tickets
    @GetMapping("/bookings")
    public List<Map<String, Object>> bookings(@AuthenticationPrincipal UserPrincipal me) {
        List<Map<String, Object>> bookings = Rows.camel(jdbc.queryForList("""
                select b.id, b.status, b.total_cents, b.failure_reason, b.created_at,
                       e.id as event_id, e.name as event_name, e.venue, e.starts_at
                from bookings b join events e on e.id = b.event_id
                where b.user_id = ? and b.status <> 'PENDING' order by b.created_at desc limit 50
                """, me.id()));
        List<Map<String, Object>> tickets = Rows.camel(jdbc.queryForList("""
                select t.id, t.booking_id, t.code, t.used_at, s.row_label, s.seat_number, s.section
                from tickets t join seats s on s.id = t.seat_id where t.user_id = ?
                order by s.row_label, s.seat_number
                """, me.id()));
        List<Map<String, Object>> out = new ArrayList<>();
        for (Map<String, Object> b : bookings) {
            Map<String, Object> m = new LinkedHashMap<>(b);
            m.put("tickets", tickets.stream().filter(t -> t.get("bookingId").equals(b.get("id"))).toList());
            out.add(m);
        }
        return out;
    }

    @GetMapping(value = "/tickets/{id}/qr", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> qr(@PathVariable UUID id, @AuthenticationPrincipal UserPrincipal me) throws Exception {
        List<String> code = jdbc.queryForList("select code from tickets where id = ? and user_id = ?", String.class, id, me.id());
        if (code.isEmpty()) throw new ApiException(HttpStatus.NOT_FOUND, "TICKET_NOT_FOUND", "Ticket not found");
        BitMatrix m = new QRCodeWriter().encode("TICKET:" + code.get(0), BarcodeFormat.QR_CODE, 320, 320);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        MatrixToImageWriter.writeToStream(m, "PNG", out);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(out.toByteArray());
    }

    @GetMapping("/notifications")
    public List<Map<String, Object>> notifications(@AuthenticationPrincipal UserPrincipal me) {
        return Rows.camel(jdbc.queryForList(
                "select id, subject, body, created_at from notifications where user_id = ? order by created_at desc limit 50", me.id()));
    }

    // ---- admin
    @GetMapping("/admin/audit")
    public List<Map<String, Object>> audit(@RequestParam(defaultValue = "100") int limit) {
        return Rows.camel(jdbc.queryForList(
                "select id, event_type, aggregate_id, event_id, payload, created_at from audit_log order by id desc limit ?",
                Math.min(Math.max(limit, 1), 500)));
    }
}
