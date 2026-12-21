-- Tomato Live Database Schema (PostgreSQL + PostGIS)
-- All critical invariants (unique active assignment, rider capacity bounds,
-- unique idempotency keys, unique webhook event IDs) are enforced at DB level.

CREATE EXTENSION IF NOT EXISTS postgis;

-- 1. Roles
CREATE TABLE roles (
    id          BIGSERIAL PRIMARY KEY,
    name        VARCHAR(32) NOT NULL UNIQUE,
    description VARCHAR(255)
);

INSERT INTO roles (name, description) VALUES
    ('CUSTOMER', 'End customer placing and tracking food orders'),
    ('RESTAURANT', 'Restaurant partner managing order preparation'),
    ('RIDER', 'Delivery rider accepting offers and streaming GPS location'),
    ('ADMIN', 'Platform administrator with full operational access');

-- 2. Users
CREATE TABLE users (
    id            UUID PRIMARY KEY,
    email         VARCHAR(255) NOT NULL UNIQUE,
    password_hash VARCHAR(255) NOT NULL,
    role_id       BIGINT NOT NULL REFERENCES roles(id),
    role_name     VARCHAR(32) NOT NULL,
    active        BOOLEAN NOT NULL DEFAULT TRUE,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at    TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_users_email ON users (email);
CREATE INDEX idx_users_role ON users (role_name);

-- 3. Customers
CREATE TABLE customers (
    id          UUID PRIMARY KEY,
    user_id     UUID NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    name        VARCHAR(150) NOT NULL,
    phone       VARCHAR(32),
    default_lat DOUBLE PRECISION,
    default_lng DOUBLE PRECISION,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_customers_user_id ON customers (user_id);

-- 4. Restaurants
CREATE TABLE restaurants (
    id          UUID PRIMARY KEY,
    user_id     UUID NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    name        VARCHAR(200) NOT NULL,
    address     VARCHAR(500),
    lat         DOUBLE PRECISION NOT NULL,
    lng         DOUBLE PRECISION NOT NULL,
    is_open     BOOLEAN NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_restaurants_user_id ON restaurants (user_id);
CREATE INDEX idx_restaurants_geog ON restaurants USING GIST ((ST_SetSRID(ST_MakePoint(lng, lat), 4326)::geography));

-- 5. Riders
CREATE TABLE riders (
    id                 UUID PRIMARY KEY,
    user_id            UUID NOT NULL UNIQUE REFERENCES users(id) ON DELETE CASCADE,
    name               VARCHAR(150) NOT NULL,
    phone              VARCHAR(32),
    capacity           INTEGER NOT NULL DEFAULT 2 CHECK (capacity >= 1 AND capacity <= 10),
    active_order_count INTEGER NOT NULL DEFAULT 0 CHECK (active_order_count >= 0 AND active_order_count <= capacity),
    online             BOOLEAN NOT NULL DEFAULT FALSE,
    last_seen_at       TIMESTAMPTZ,
    last_location_ts   TIMESTAMPTZ,
    current_lat        DOUBLE PRECISION,
    current_lng        DOUBLE PRECISION,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_riders_user_id ON riders (user_id);
CREATE INDEX idx_riders_availability ON riders (online, active_order_count, last_seen_at);
CREATE INDEX idx_riders_geog ON riders USING GIST ((ST_SetSRID(ST_MakePoint(current_lng, current_lat), 4326)::geography))
    WHERE current_lat IS NOT NULL AND current_lng IS NOT NULL;

-- 6. Orders
CREATE TABLE orders (
    id                     UUID PRIMARY KEY,
    customer_id            UUID NOT NULL REFERENCES customers(id),
    restaurant_id          UUID NOT NULL REFERENCES restaurants(id),
    assigned_rider_id      UUID REFERENCES riders(id),
    status                 VARCHAR(32) NOT NULL CHECK (status IN ('PLACED', 'ACCEPTED', 'READY', 'PICKED_UP', 'DELIVERED', 'CANCELLED')),
    payment_status         VARCHAR(32) NOT NULL CHECK (payment_status IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED')),
    total                  NUMERIC(12, 2) NOT NULL CHECK (total >= 0),
    delivery_lat           DOUBLE PRECISION NOT NULL,
    delivery_lng           DOUBLE PRECISION NOT NULL,
    delivery_address       VARCHAR(500),
    estimated_prep_minutes INTEGER NOT NULL DEFAULT 15,
    idempotency_key        VARCHAR(255),
    version                BIGINT NOT NULL DEFAULT 0,
    created_at             TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    paid_at                TIMESTAMPTZ,
    accepted_at            TIMESTAMPTZ,
    ready_at               TIMESTAMPTZ,
    picked_up_at           TIMESTAMPTZ,
    delivered_at           TIMESTAMPTZ,
    cancelled_at           TIMESTAMPTZ,
    cancellation_reason    VARCHAR(500),
    updated_at             TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_orders_customer ON orders (customer_id, created_at DESC);
CREATE INDEX idx_orders_restaurant ON orders (restaurant_id, status, created_at DESC);
CREATE INDEX idx_orders_rider ON orders (assigned_rider_id, status);
CREATE INDEX idx_orders_status ON orders (status, updated_at DESC);
CREATE UNIQUE INDEX uq_orders_customer_idempotency ON orders (customer_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

-- 7. Order Items
CREATE TABLE order_items (
    id         UUID PRIMARY KEY,
    order_id   UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    item_name  VARCHAR(200) NOT NULL,
    quantity   INTEGER NOT NULL CHECK (quantity >= 1),
    unit_price NUMERIC(12, 2) NOT NULL CHECK (unit_price >= 0),
    line_total NUMERIC(12, 2) NOT NULL CHECK (line_total >= 0)
);

CREATE INDEX idx_order_items_order_id ON order_items (order_id);

-- 8. Payments
CREATE TABLE payments (
    id                 UUID PRIMARY KEY,
    order_id           UUID NOT NULL UNIQUE REFERENCES orders(id) ON DELETE CASCADE,
    amount             NUMERIC(12, 2) NOT NULL CHECK (amount >= 0),
    status             VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'PAID', 'FAILED', 'REFUNDED')),
    provider_reference VARCHAR(255),
    paid_at            TIMESTAMPTZ,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_payments_order_id ON payments (order_id);

-- 9. Payment Webhook Events (Replay & Audit Log)
CREATE TABLE payment_webhook_events (
    id                UUID PRIMARY KEY,
    event_id          VARCHAR(255) NOT NULL UNIQUE,
    event_type        VARCHAR(100) NOT NULL,
    order_id          UUID REFERENCES orders(id),
    amount            NUMERIC(12, 2),
    payload_hash      VARCHAR(128) NOT NULL,
    signature_valid   BOOLEAN NOT NULL,
    processing_status VARCHAR(32) NOT NULL CHECK (processing_status IN ('PROCESSED', 'DUPLICATE', 'REJECTED', 'FAILED')),
    error_message     VARCHAR(500),
    received_at       TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    processed_at      TIMESTAMPTZ
);

CREATE INDEX idx_webhook_events_event_id ON payment_webhook_events (event_id);
CREATE INDEX idx_webhook_events_order_id ON payment_webhook_events (order_id);

-- 10. Idempotency Records
CREATE TABLE idempotency_records (
    id              UUID PRIMARY KEY,
    customer_id     UUID NOT NULL REFERENCES customers(id) ON DELETE CASCADE,
    idempotency_key VARCHAR(255) NOT NULL,
    request_hash    VARCHAR(128) NOT NULL,
    order_id        UUID REFERENCES orders(id) ON DELETE SET NULL,
    response_status INTEGER NOT NULL,
    response_body   TEXT NOT NULL,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_idempotency_customer_key UNIQUE (customer_id, idempotency_key)
);

CREATE INDEX idx_idempotency_created_at ON idempotency_records (created_at);

-- 11. Rider Locations (Selective historical snapshots, NOT 5s spam)
CREATE TABLE rider_locations (
    id          BIGSERIAL PRIMARY KEY,
    rider_id    UUID NOT NULL REFERENCES riders(id) ON DELETE CASCADE,
    lat         DOUBLE PRECISION NOT NULL,
    lng         DOUBLE PRECISION NOT NULL,
    recorded_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_rider_locations_rider_time ON rider_locations (rider_id, recorded_at DESC);

-- 12. Dispatch Jobs
CREATE TABLE dispatch_jobs (
    id                UUID PRIMARY KEY,
    order_id          UUID NOT NULL UNIQUE REFERENCES orders(id) ON DELETE CASCADE,
    stream_message_id VARCHAR(100),
    status            VARCHAR(32) NOT NULL CHECK (status IN ('QUEUED', 'OFFER_SENT', 'ASSIGNED', 'EXHAUSTED', 'CANCELLED', 'DEAD_LETTER')),
    attempt_count     INTEGER NOT NULL DEFAULT 0,
    next_retry_at     TIMESTAMPTZ,
    last_error        VARCHAR(500),
    created_at        TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at        TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_dispatch_jobs_status_retry ON dispatch_jobs (status, next_retry_at);

-- 13. Rider Offers
CREATE TABLE rider_offers (
    id           UUID PRIMARY KEY,
    order_id     UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    rider_id     UUID NOT NULL REFERENCES riders(id) ON DELETE CASCADE,
    status       VARCHAR(32) NOT NULL CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'SUPERSEDED')),
    offered_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    expires_at   TIMESTAMPTZ NOT NULL,
    responded_at TIMESTAMPTZ,
    distance_km  DOUBLE PRECISION,
    score        DOUBLE PRECISION
);

CREATE INDEX idx_rider_offers_rider_status ON rider_offers (rider_id, status, expires_at);
CREATE INDEX idx_rider_offers_order_status ON rider_offers (order_id, status);
CREATE INDEX idx_rider_offers_pending_expiry ON rider_offers (status, expires_at) WHERE status = 'PENDING';
CREATE UNIQUE INDEX uq_rider_offers_one_pending_per_order ON rider_offers (order_id) WHERE status = 'PENDING';

-- 14. Rider Assignments (CRITICAL: At most ONE active assignment per order)
CREATE TABLE rider_assignments (
    id             UUID PRIMARY KEY,
    order_id       UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    rider_id       UUID NOT NULL REFERENCES riders(id) ON DELETE CASCADE,
    active         BOOLEAN NOT NULL DEFAULT TRUE,
    assigned_at    TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    released_at    TIMESTAMPTZ,
    release_reason VARCHAR(100)
);

CREATE UNIQUE INDEX uq_active_assignment_per_order ON rider_assignments (order_id) WHERE active = TRUE;
CREATE INDEX idx_rider_assignments_rider_active ON rider_assignments (rider_id, active);

-- 15. Order Tracking Events
CREATE TABLE order_tracking_events (
    id          UUID PRIMARY KEY,
    order_id    UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    event_type  VARCHAR(64) NOT NULL,
    status      VARCHAR(32),
    message     VARCHAR(500),
    lat         DOUBLE PRECISION,
    lng         DOUBLE PRECISION,
    eta_minutes INTEGER,
    created_at  TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_order_tracking_events_order_time ON order_tracking_events (order_id, created_at ASC);

-- 16. Delay Classifications
CREATE TABLE delay_classifications (
    id            UUID PRIMARY KEY,
    order_id      UUID NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    category      VARCHAR(64) NOT NULL CHECK (category IN (
        'RESTAURANT_PREPARATION_DELAY',
        'NO_RIDER_AVAILABLE',
        'RIDER_ASSIGNMENT_DELAY',
        'RIDER_TRAVEL_DELAY',
        'PAYMENT_DELAY',
        'UNKNOWN'
    )),
    confidence    DOUBLE PRECISION NOT NULL DEFAULT 1.0,
    evidence_json TEXT NOT NULL,
    summary       VARCHAR(500) NOT NULL,
    classified_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_delay_classifications_order ON delay_classifications (order_id, classified_at DESC);
