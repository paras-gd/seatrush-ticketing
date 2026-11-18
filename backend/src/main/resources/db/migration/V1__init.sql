create table users (
    id            uuid primary key,
    email         varchar(255) not null unique,
    password_hash varchar(100) not null,
    name          varchar(120) not null,
    role          varchar(20)  not null check (role in ('USER','ORGANISER','ADMIN')),
    created_at    timestamptz  not null default now()
);

create table events (
    id           uuid primary key,
    organiser_id uuid         not null references users (id),
    name         varchar(200) not null,
    venue        varchar(200) not null,
    description  text,
    starts_at    timestamptz  not null,
    waiting_room boolean      not null default false,
    status       varchar(20)  not null default 'ON_SALE',
    created_at   timestamptz  not null default now()
);

create table seats (
    id              uuid primary key,
    event_id        uuid        not null references events (id),
    section         varchar(40) not null,
    row_label       varchar(10) not null,
    seat_number     int         not null,
    price_cents     int         not null,
    status          varchar(10) not null default 'AVAILABLE' check (status in ('AVAILABLE','HELD','SOLD')),
    hold_id         uuid,
    hold_expires_at timestamptz,
    constraint uq_seat unique (event_id, row_label, seat_number)
);
create index idx_seats_event on seats (event_id);
create index idx_seats_hold on seats (hold_id) where hold_id is not null;

create table holds (
    id         uuid primary key,
    user_id    uuid        not null references users (id),
    event_id   uuid        not null references events (id),
    status     varchar(12) not null check (status in ('ACTIVE','CHECKOUT','CONFIRMED','EXPIRED','RELEASED')),
    seat_count int         not null,
    total_cents int        not null,
    expires_at timestamptz not null,
    created_at timestamptz not null default now()
);
-- a user can only have one live hold per event
create unique index uq_active_hold on holds (user_id, event_id) where status in ('ACTIVE','CHECKOUT');
create index idx_holds_expiry on holds (expires_at) where status = 'ACTIVE';

create table bookings (
    id             uuid primary key,
    hold_id        uuid        not null unique references holds (id),
    user_id        uuid        not null references users (id),
    event_id       uuid        not null references events (id),
    status         varchar(12) not null check (status in ('PENDING','CONFIRMED','FAILED')),
    total_cents    int         not null,
    failure_reason text,
    created_at     timestamptz not null default now(),
    updated_at     timestamptz not null default now()
);
create index idx_bookings_user on bookings (user_id, created_at desc);
create index idx_bookings_event on bookings (event_id, created_at);

create table payments (
    id             uuid primary key,
    booking_id     uuid        not null references bookings (id),
    amount_cents   int         not null,
    status         varchar(12) not null,
    provider_ref   varchar(60),
    failure_reason text,
    created_at     timestamptz not null default now()
);

-- hard guarantee against overselling: a seat can only ever be ticketed once
create table tickets (
    id         uuid primary key,
    booking_id uuid        not null references bookings (id),
    seat_id    uuid        not null unique references seats (id),
    event_id   uuid        not null references events (id),
    user_id    uuid        not null references users (id),
    code       varchar(40) not null unique,
    created_at timestamptz not null default now()
);
create index idx_tickets_user on tickets (user_id);

create table outbox (
    id             bigserial primary key,
    aggregate_type varchar(30) not null,
    aggregate_id   uuid        not null,
    event_id       uuid        not null,
    event_type     varchar(40) not null,
    payload        text        not null,
    created_at     timestamptz not null default now(),
    published      boolean     not null default false
);
create index idx_outbox_unpublished on outbox (id) where published = false;

create table audit_log (
    id           bigserial primary key,
    outbox_id    bigint      not null unique,
    event_type   varchar(40) not null,
    aggregate_id uuid        not null,
    event_id     uuid        not null,
    payload      text        not null,
    created_at   timestamptz not null default now()
);

create table notifications (
    id         uuid primary key,
    user_id    uuid         not null references users (id),
    outbox_id  bigint       not null,
    subject    varchar(200) not null,
    body       text         not null,
    created_at timestamptz  not null default now(),
    constraint uq_notification unique (outbox_id, user_id)
);
create index idx_notifications_user on notifications (user_id, created_at desc);

create table idempotency_keys (
    key          varchar(100) not null,
    user_id      uuid         not null,
    request_hash varchar(100) not null,
    status       varchar(12)  not null,
    response     text,
    created_at   timestamptz  not null default now(),
    primary key (key, user_id)
);
