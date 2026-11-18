package com.ticketing.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticketing.config.AppProps;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Payment gateway facade.
 *  - Default: a built-in simulator. Token "tok_fail" is always declined; others can fail at a configurable rate.
 *  - If STRIPE_SECRET_KEY is set (use a sk_test_ key!), charges go to Stripe test mode via its REST API.
 *    The browser still sends "tok_visa" / "tok_fail"; these are mapped to Stripe's test payment methods.
 */
@Service
public class PaymentService {
    public record Result(boolean success, String reference, String reason) {}

    private final JdbcTemplate jdbc;
    private final AppProps props;
    private final ObjectMapper om;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    public PaymentService(JdbcTemplate jdbc, AppProps props, ObjectMapper om) {
        this.jdbc = jdbc;
        this.props = props;
        this.om = om;
    }

    public Result charge(UUID bookingId, int amountCents, String token) {
        Result r = props.stripeEnabled() ? stripeCharge(bookingId, amountCents, token) : simulate(token);
        jdbc.update("insert into payments(id, booking_id, amount_cents, status, provider_ref, failure_reason) values (?,?,?,?,?,?)",
                UUID.randomUUID(), bookingId, amountCents, r.success() ? "SUCCESS" : "FAILED", r.reference(), r.reason());
        return r;
    }

    /** Used when ticket issuance fails after a successful charge. */
    public void refund(UUID bookingId) {
        if (props.stripeEnabled()) {
            List<String> refs = jdbc.queryForList(
                    "select provider_ref from payments where booking_id = ? and status = 'SUCCESS'", String.class, bookingId);
            for (String intent : refs) {
                try {
                    stripePost("/v1/refunds", Map.of("payment_intent", intent), "refund-" + bookingId);
                } catch (Exception e) {
                    throw new IllegalStateException("Stripe refund failed for " + intent, e);
                }
            }
        }
        jdbc.update("update payments set status = 'REFUNDED' where booking_id = ? and status = 'SUCCESS'", bookingId);
    }

    // ---------------------------------------------------------------- simulator
    private Result simulate(String token) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(40, 160)); // pretend network latency
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        boolean declined = "tok_fail".equals(token) || ThreadLocalRandom.current().nextDouble() < props.paymentFailureRate();
        return declined
                ? new Result(false, null, "CARD_DECLINED")
                : new Result(true, "pay_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16), null);
    }

    // ---------------------------------------------------------------- Stripe (test mode)
    private Result stripeCharge(UUID bookingId, int amountCents, String token) {
        String pm = "tok_fail".equals(token) ? "pm_card_chargeDeclined"
                : (token != null && token.startsWith("pm_") ? token : "pm_card_visa");
        Map<String, String> form = new LinkedHashMap<>();
        form.put("amount", String.valueOf(amountCents));
        form.put("currency", "usd");
        form.put("payment_method", pm);
        form.put("confirm", "true");
        form.put("automatic_payment_methods[enabled]", "true");
        form.put("automatic_payment_methods[allow_redirects]", "never");
        form.put("metadata[booking_id]", bookingId.toString());
        try {
            // the booking id doubles as Stripe's idempotency key, so a retried charge can never double-bill
            JsonNode res = stripePost("/v1/payment_intents", form, "charge-" + bookingId);
            if (res.has("error")) {
                JsonNode e = res.get("error");
                String code = e.has("decline_code") ? e.get("decline_code").asText()
                        : e.has("code") ? e.get("code").asText() : "stripe_error";
                return new Result(false, null, "CARD_DECLINED:" + code);
            }
            if ("succeeded".equals(res.path("status").asText())) {
                return new Result(true, res.get("id").asText(), null);
            }
            return new Result(false, null, "PAYMENT_" + res.path("status").asText("unknown").toUpperCase());
        } catch (Exception e) {
            throw new IllegalStateException("Stripe call failed", e);
        }
    }

    private JsonNode stripePost(String path, Map<String, String> form, String idempotencyKey) throws Exception {
        String body = form.entrySet().stream()
                .map(e -> URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8) + "=" + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
                .collect(Collectors.joining("&"));
        HttpRequest req = HttpRequest.newBuilder(URI.create("https://api.stripe.com" + path))
                .header("Authorization", "Bearer " + props.stripeSecretKey())
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("Idempotency-Key", idempotencyKey)
                .timeout(Duration.ofSeconds(20))
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build();
        HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
        return om.readTree(res.body());
    }
}
