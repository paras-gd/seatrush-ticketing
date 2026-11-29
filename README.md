# SeatRush — High-Concurrency Event Ticketing & Seat Reservation Platform

Team Exception Handlers · Group 3Q34

A ticketing backend + web UI designed around one guarantee: **a seat can never be sold twice**, even when
thousands of people click on it in the same instant.

## Run it with Spring Boot (no Docker for the app)

Infrastructure (PostgreSQL, Redis, Kafka) still runs in Docker; the application runs as a plain Spring Boot process and serves the web UI itself.

Requirements: Docker Desktop, Node.js, **Java 21** (Spring Boot 3 does not run on Java 8/11).

```bat
run-local.bat
```
or manually:
```bash
docker compose up -d postgres redis kafka
cd frontend && npm install && npm run build && cd ..
xcopy /E /I /Y frontend\dist backend\src\main\resources\static      # Windows (use cp -r on Mac/Linux)
cd backend && mvnw spring-boot:run                                      # ./mvnw on Mac/Linux
```
Open http://localhost:8080 (demo logins as below). The backend reads secrets from the project's `.env` automatically.

## Run it with Docker (everything in containers)

Only Docker Desktop is required (Java and Node are used *inside* the build containers).

```bash
docker compose up --build -d
```

| What | URL |
|---|---|
| Web app | http://localhost:3000 |
| REST API | http://localhost:8080 |
| Swagger / OpenAPI | http://localhost:8080/swagger-ui.html |
| Health / Prometheus | http://localhost:8080/actuator/health · `/actuator/prometheus` |

Demo accounts (password `password123`): `user@demo.com`, `buyer@demo.com`, `organiser@demo.com`, `admin@demo.com`.
A "Sold-Out Gala" event is seeded to show the sold-out state.

### Configuration & security
Copy `.env.example` to `.env` and change the secrets before deploying anywhere shared (`JWT_SECRET`, `POSTGRES_PASSWORD`).
The backend logs a warning if the default JWT secret is still in use. Organisers are created by an admin
(Admin page → Users & organisers); set `ALLOW_ORGANISER_SIGNUP=true` only for demos. CORS is limited to `ALLOWED_ORIGINS`,
and the database/Redis ports are bound to `127.0.0.1` only.

### Real payments (optional)
By default payments use a built-in simulator. Set `STRIPE_SECRET_KEY=sk_test_...` in `.env` to charge through Stripe **test mode**
instead (the UI's "declined card" checkbox maps to Stripe's test decline card). Note: the Stripe path has not been run against a
live Stripe account in this repo's test suite.

### Extra features
- **Door check-in:** Organiser page → Door check-in. Paste or scan a ticket's QR content; each ticket can be checked in exactly once.
- **Admin page:** live audit trail of every domain event, user list, organiser creation.
- **Leave queue:** shoppers who walk away free their waiting-room slot automatically.

## Prove "zero oversold seats"

```bash
node loadtest/oversell-test.mjs --users 500 --rows 10 --cols 10        # 500 buyers fight over 100 seats
node loadtest/oversell-test.mjs --users 300 --waiting-room             # same, but through the virtual queue
```
Every buyer also "double-clicks" Pay (two simultaneous requests, same idempotency key). The script checks that no
seat was claimed twice, that the DB's SOLD count equals the confirmed tickets, and that both clicks returned the same booking.

Failure-scenario tests (hold expiry, race for one seat, idempotent replay, Kafka outage + outbox recovery):

```bash
HOLD_TTL_SECONDS=8 docker compose up -d backend     # short holds for the test
node loadtest/resilience-test.mjs
docker compose up -d backend                        # back to the normal 5-minute hold
```

Automated JUnit tests (36 integration tests against real PostgreSQL + Redis, in a separate `ticketing_test` database):

```bash
docker compose up -d postgres redis
docker compose exec postgres psql -U ticketing -d ticketing -c "create database ticketing_test"   # once
docker compose --profile test run --rm backend-tests
```
They cover: 100 users racing for one seat (exactly one wins), overlapping multi-seat holds, the checkout saga (success,
declined-card compensation, idempotent replay, simultaneous double-click, key reuse), hold expiry and sweeper, the waiting room,
Kafka consumers under redelivery, and HTTP security rules end to end.

## Documentation
- [`docs/ARCHITECTURE.md`](docs/ARCHITECTURE.md) – diagrams: system, booking flow, checkout saga, data model, Kafka topics
- [`docs/TEST-REPORT.md`](docs/TEST-REPORT.md) – load-test and correctness evidence (1,000 buyers, zero oversold seats)
- [`docs/DEMO-SCRIPT.md`](docs/DEMO-SCRIPT.md) – 5-minute presentation walkthrough
- [`docs/DEPLOY.md`](docs/DEPLOY.md) – put it on a server with HTTPS (`docker-compose.prod.yml` + Caddy)

CI: every push runs the JUnit suite, builds the frontend and builds the Docker images (GitHub Actions).

## Architecture

```
Browser (React) ──► nginx ──► Spring Boot API ──► PostgreSQL  (source of truth, row locks)
        ▲  SSE                    │   │  └──────► Redis       (hold timers, seat-map cache, queue, counters, rate limits)
        │                         │   └─ outbox ─► Kafka ──► consumers: audit · notifications · dashboard · realtime(SSE)
        └───────────── live seat + dashboard updates ◄──────────────┘
```

**Booking flow**
1. *(optional)* **Waiting room** – `join` publishes to Kafka (`waiting-room.joins`, keyed by event), a consumer appends to a Redis queue, and an admitter lets in `ADMISSION_BATCH` users/second up to `ADMISSION_CAPACITY` concurrent shoppers.
2. **Hold** – `SELECT … FOR UPDATE SKIP LOCKED` on the seat rows inside one transaction; contended seats fail fast with `409 SEATS_UNAVAILABLE`. Hold lasts `HOLD_TTL_SECONDS` (default 5 min). Expiry deadlines are kept in a Redis sorted set; a sweeper releases due holds (a DB scan every 30 s is the safety net).
3. **Checkout saga** (`Idempotency-Key` header required)
   reserve (lock hold, create PENDING booking) → pay (simulated provider, outside any DB transaction) → issue tickets & mark seats SOLD.
   If payment fails, a **compensating step** releases the seats and marks the booking FAILED.
4. **Transactional outbox** – every state change writes an `outbox` row in the same transaction; a relay publishes to Kafka (`ticketing.events`) and marks it sent only after the broker acks.
5. **Consumers** (independent groups, idempotent): audit trail, notifications (mock e-mail + in-app), organiser dashboard counters, real-time seat updates to browsers over SSE.

**Why overselling is impossible** (defence in depth)
- Row locks in the hold transaction (only one transaction can move a seat to HELD).
- `UNIQUE (seat_id)` on `tickets` – the database itself refuses a second ticket for a seat.
- Unique partial index: one live hold per user per event.
- Idempotency table: retries/double-clicks replay the stored result instead of re-executing.

## Tech stack
Java 21 · Spring Boot 3.3 (Web, Security/JWT, JDBC, Actuator) · PostgreSQL 16 + Flyway · Redis 7 · Apache Kafka (KRaft) ·
ZXing (QR codes) · springdoc OpenAPI · React 18 + Vite + TypeScript + Recharts · Docker Compose · nginx.

## Main API
| Method | Path | Notes |
|---|---|---|
| POST | `/api/auth/register` · `/api/auth/login` | JWT |
| GET | `/api/events`, `/api/events/{id}`, `/api/events/{id}/seats` | public |
| GET | `/api/events/{id}/stream` | SSE live seat updates |
| POST/GET | `/api/events/{id}/waiting-room/join` · `/status` | queue |
| POST | `/api/holds` · GET `/api/holds/{id}` · DELETE `/api/holds/{id}` | seat holds |
| POST | `/api/checkout` | header `Idempotency-Key`, body `{holdId, paymentToken}` (`tok_fail` = declined card) |
| GET | `/api/bookings` · `/api/tickets/{id}/qr` · `/api/notifications` | my tickets |
| POST/GET | `/api/organiser/events` · `/{id}/dashboard` · `/{id}/stream` | organiser |
| POST | `/api/organiser/checkin` | `{code}` – door check-in |
| GET | `/api/admin/audit` · `/api/admin/users` · POST `/api/admin/organisers` | admin |

## Configuration (env vars)
`HOLD_TTL_SECONDS`, `ADMISSION_BATCH`, `ADMISSION_CAPACITY`, `PAYMENT_FAILURE_RATE` (0–1, random declines),
`RATE_LIMIT_PER_MINUTE`, `RATE_LIMIT_AUTH_PER_MINUTE`, `JWT_SECRET`.

## Project layout
```
backend/    Spring Boot service (service/ = business logic, messaging/ = outbox + Kafka consumers, web/ = REST)
frontend/   React app served by nginx (proxies /api to the backend, SSE-safe)
loadtest/   oversell-test.mjs
docker-compose.yml
```
