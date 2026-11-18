# Architecture

Diagrams are Mermaid and render directly on GitHub.

## 1. System overview

```mermaid
flowchart LR
    B[Browser<br/>React + Vite] -->|HTTPS /api| N[nginx]
    N --> API[Spring Boot API<br/>Java 21, virtual threads]
    B -.->|SSE live updates| N
    API -->|row locks, source of truth| PG[(PostgreSQL)]
    API -->|hold timers, seat-map cache,<br/>waiting-room queue, rate limits| R[(Redis)]
    API -->|outbox relay| K{{Kafka}}
    K --> C1[Audit consumer]
    K --> C2[Notification consumer]
    K --> C3[Dashboard consumer]
    K --> C4[Realtime consumer]
    C1 --> PG
    C2 --> PG
    C3 --> R
    C4 -.->|SSE| B
    B -->|join queue| API
    API -->|waiting-room.joins| K
```

## 2. Booking flow

```mermaid
flowchart TD
    A[User opens event] --> W{Waiting room<br/>enabled?}
    W -- yes --> Q[Join queue<br/>Kafka -> Redis ZSET]
    Q --> ADM[Admitted in batches<br/>capacity-limited]
    W -- no --> S
    ADM --> S[Pick up to 6 seats]
    S --> H[POST /holds<br/>SELECT ... FOR UPDATE SKIP LOCKED]
    H -- seat taken --> X1[409 - pick again]
    H -- ok --> T[Hold active<br/>5-minute timer in Redis]
    T -- timer ends --> EXP[Sweeper expires hold,<br/>seats released]
    T --> CO[POST /checkout<br/>Idempotency-Key]
    CO --> P{Payment}
    P -- success --> OK[Seats SOLD<br/>tickets + QR issued]
    P -- declined --> COMP[Compensation:<br/>release seats, booking FAILED]
    OK --> OB[(Outbox row<br/>same transaction)]
    COMP --> OB
    OB --> KF{{Kafka}} --> EFF[Audit, notifications,<br/>dashboard, live seat updates]
```

## 3. Checkout saga (sequence)

```mermaid
sequenceDiagram
    participant U as Browser
    participant API as CheckoutService
    participant DB as PostgreSQL
    participant PAY as Payment gateway
    participant K as Kafka (via outbox)
    U->>API: POST /checkout (Idempotency-Key)
    API->>DB: insert idempotency key (IN_PROGRESS)
    alt key already used
        API-->>U: replay stored result (same booking)
    else first time
        API->>DB: TX1: lock hold, create PENDING booking, outbox BookingCreated
        API->>PAY: charge (no DB locks held)
        alt payment ok
            API->>DB: TX2: seats SOLD, tickets issued, booking CONFIRMED, outbox BookingConfirmed
        else declined / error
            API->>DB: TX2': release seats, booking FAILED, outbox PaymentFailed
        end
        API->>DB: store response, key COMPLETED
        API-->>U: result
        DB-->>K: outbox relay publishes events
    end
```

## 4. Why a seat can never be sold twice (defence in depth)

| Layer | Mechanism |
|---|---|
| 1. Hold creation | Seat rows locked with `FOR UPDATE SKIP LOCKED` in one transaction; only one transaction can move a seat to HELD |
| 2. Database constraint | `UNIQUE (seat_id)` on `tickets` — the database itself refuses a second ticket for a seat |
| 3. One live hold per user/event | Unique partial index on `holds (user_id, event_id)` for active states |
| 4. Idempotency | Retries and double-clicks replay the stored result instead of running the saga again |
| 5. Hold validity at checkout | Hold must be `ACTIVE`, unexpired and still own its seats |

## 5. Data model

```mermaid
erDiagram
    USERS ||--o{ EVENTS : organises
    EVENTS ||--o{ SEATS : has
    USERS ||--o{ HOLDS : places
    EVENTS ||--o{ HOLDS : "held for"
    HOLDS ||--o| BOOKINGS : "becomes"
    BOOKINGS ||--o{ PAYMENTS : "paid by"
    BOOKINGS ||--o{ TICKETS : issues
    SEATS ||--o| TICKETS : "ticketed once"
    USERS ||--o{ NOTIFICATIONS : receives
    USERS {
        uuid id PK
        string email UK
        string role "USER, ORGANISER, ADMIN"
    }
    EVENTS {
        uuid id PK
        uuid organiser_id FK
        boolean waiting_room
        timestamptz starts_at
    }
    SEATS {
        uuid id PK
        uuid event_id FK
        string row_label
        int seat_number
        string status "AVAILABLE, HELD, SOLD"
        uuid hold_id
        timestamptz hold_expires_at
    }
    HOLDS {
        uuid id PK
        string status "ACTIVE, CHECKOUT, CONFIRMED, EXPIRED, RELEASED"
        timestamptz expires_at
    }
    BOOKINGS {
        uuid id PK
        uuid hold_id FK
        string status "PENDING, CONFIRMED, FAILED"
    }
    TICKETS {
        uuid id PK
        uuid seat_id UK
        string code UK
        timestamptz used_at
    }
```

Supporting tables: `outbox` (events awaiting Kafka), `audit_log` (consumed events, unique per outbox id), `idempotency_keys`
(key + user → stored response), `payments`, `notifications`.

## 6. Kafka topics and consumers

| Topic | Key | Consumers (each its own group) |
|---|---|---|
| `ticketing.events` (3 partitions) | event id | `audit-service`, `notification-service`, `dashboard-service`, `realtime-*` (one per instance, SSE fan-out) |
| `waiting-room.joins` (3 partitions) | event id | `waiting-room-service` (appends to the Redis queue in arrival order) |

Delivery is at-least-once; every consumer is idempotent (unique constraints on `outbox_id`, `SET NX` dedupe keys, `ZADD NX`).
