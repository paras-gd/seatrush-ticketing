# Test & Load-Test Report

Run on 18 Nov 2026 on a single Windows 11 laptop. The whole stack (backend, PostgreSQL, Redis, Kafka, frontend) **and** the
load generator ran on the same machine inside Docker Desktop, with one backend instance. Numbers are therefore indicative,
not production capacity figures; the correctness results are what matter.

## 1. Oversell test — 1,000 buyers, 100 seats

`node loadtest/oversell-test.mjs --users 1000 --rows 10 --cols 10`

1,000 registered users fire at the same moment, each trying to hold 2 randomly chosen seats out of 100 (heavy overlap on purpose).
Every winner then double-clicks **Pay** (two simultaneous requests with the same idempotency key).

| Metric | Result |
|---|---|
| Holds granted / refused (seat taken) | 47 / 953 |
| Payments confirmed | 47 |
| Network / server errors | **0** |
| Double-click returned a different booking | **0** |
| Seats SOLD in the database | 94 of 100 |
| Seats claimed by buyers (client view) | 94, **0 duplicates** |
| Dashboard "sold" | 94 (matches) |
| Hold latency p50 / p95 | 1.9 s / 2.4 s |
| Pay latency p50 / p95 | 1.4 s / 1.6 s |

**Verdict: PASS — zero oversold seats, zero double bookings.**

Notes
- 94 (not 100) seats sold because buyers pick pairs at random; the remaining 6 seats are singletons nobody was left to claim.
- Latency is high because 1,000 simultaneous requests share one laptop with the load generator. Failing fast on contested seats
  (`SKIP LOCKED`) is what keeps the 953 losers from piling up on database locks.
- A first 1,000-buyer run showed 334 *network* errors: Tomcat's default queue of 100 pending connections overflowed under the
  flash crowd. Correctness still held (0 oversold), but we raised `server.tomcat.accept-count` to 2000, after which errors dropped to 0.

## 2. Waiting-room run — 200 buyers

`node loadtest/oversell-test.mjs --users 200 --waiting-room` — every buyer joins the Kafka-backed queue and is admitted in
batches before holding. Result: PASS, zero duplicates (76 of 100 seats sold in that run).

## 3. Database integrity checks (after all runs)

| Check | Result |
|---|---|
| Seats with more than one ticket | 0 |
| SOLD seats vs tickets issued | 276 = 276 |
| Outbox rows not yet published to Kafka | 0 |
| Outbox rows vs audit-log rows (no event lost) | 415 = 415 |

## 4. Failure scenarios — `node loadtest/resilience-test.mjs`

All 12 checks pass:

- Two users racing for one seat → exactly one wins, the other gets `409`.
- A second live hold by the same user on the same event is refused.
- A hold expires → seat is released, hold marked `EXPIRED`, checkout on it is refused.
- Retrying checkout with the same idempotency key returns the same booking; only one ticket exists.
- Re-using a key for a different hold is rejected (`422`).
- **Kafka stopped:** bookings still succeed, events wait in the outbox, and after Kafka returns the outbox drains and the audit log catches up with nothing lost.

## 5. JUnit integration tests — 36 tests, all passing

`docker compose --profile test run --rm backend-tests` (real PostgreSQL + Redis, separate `ticketing_test` database)

| Test class | Tests | Covers |
|---|---|---|
| HoldConcurrencyTest | 4 | 100 users → one seat (exactly 1 winner); overlapping multi-seat holds never share a seat; one hold per user; max 6 seats |
| CheckoutSagaTest | 7 | happy path; declined-card compensation; idempotent replay; key reuse; 4 simultaneous double-clicks book once; foreign hold refused; DB refuses a 2nd ticket per seat |
| HoldExpiryAndWaitingRoomTest | 5 | expiry worker; overdue seat re-sold; expired hold can't be paid; release rules; waiting-room admit / leave |
| EventConsumersTest | 2 | Kafka consumers idempotent under triple redelivery (audit, notifications, dashboard counters) |
| CheckInTest | 5 | check-in once only; QR prefix; unknown code; wrong organiser; 10 simultaneous scans → 1 success |
| OrganiserSignupDisabledTest | 4 | admin-only organiser creation; self-signup blocked; admin endpoints locked to admins |
| ApiSecurityTest | 9 | auth rules, validation errors, role checks, full HTTP booking flow with QR download |

The same suite runs on every push via GitHub Actions (`.github/workflows/ci.yml`).

## 6. Manual UI checks

Booking with countdown and QR tickets, declined-card rollback, waiting-room admission, live seat colour change when another
user holds a seat, organiser live dashboard, door check-in, admin audit trail.

## 7. Known limitations

- Stripe test-mode payments are implemented but were not run against a real Stripe account in this test suite.
- Single backend instance tested; the design (row locks, Redis, Kafka consumer groups) is built to scale horizontally, but multi-instance behaviour was not load-tested.
- If the server crashes between payment and saving the final result, that request's idempotency key stays `IN_PROGRESS` (no automatic recovery job yet).
