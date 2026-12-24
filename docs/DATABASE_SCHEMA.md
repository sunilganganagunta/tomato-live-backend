# Tomato Live — Database Schema & Integrity Constraints

Managed by **Flyway** (`src/main/resources/db/migration/V1__init_schema.sql`) on **PostgreSQL 16 + PostGIS 3.4**. Hibernate runs with `ddl-auto: validate` so schema drift is caught immediately on startup.

This describes the migration and configured local Compose versions. The latest audit did not start a database, so migration success and the live table/index state were not verified in this run.

## ER Diagram

```mermaid
erDiagram
    roles ||--o{ users : assigns
    users ||--o| customers : links
    users ||--o| restaurants : links
    users ||--o| riders : links
    customers ||--o{ orders : places
    restaurants ||--o{ orders : fulfills
    riders ||--o{ orders : delivers
    orders ||--|{ order_items : has
    orders ||--|| payments : tracks
    orders ||--o{ payment_webhook_events : audits
    customers ||--o{ idempotency_records : scopes
    riders ||--o{ rider_locations : snapshots
    orders ||--o| dispatch_jobs : outbox
    orders ||--o{ rider_offers : offers
    riders ||--o{ rider_offers : receives
    orders ||--o{ rider_assignments : assigns
    riders ||--o{ rider_assignments : holds
    orders ||--o{ order_tracking_events : logs
    orders ||--o{ delay_classifications : classifies
```

## Critical Database Constraints (Final Correctness Authority)

| Table | Constraint / Index | Purpose |
|---|---|---|
| `riders` | `CHECK (capacity >= 1 AND capacity <= 10)` and `CHECK (active_order_count >= 0 AND active_order_count <= capacity)` | Physically prevents rider capacity overflow or negative counts |
| `orders` | `uq_orders_customer_idempotency UNIQUE (customer_id, idempotency_key) WHERE idempotency_key IS NOT NULL` | Prevents duplicate order rows under concurrent retries |
| `idempotency_records` | `uq_idempotency_customer_key UNIQUE (customer_id, idempotency_key)` | Guarantees exactly-once order creation per customer+key |
| `payment_webhook_events` | `event_id VARCHAR(255) NOT NULL UNIQUE` | Blocks webhook replay & ensures idempotent processing |
| `rider_offers` | `uq_rider_offers_one_pending_per_order UNIQUE (order_id) WHERE status = 'PENDING'` | Ensures at most one active pending offer per order at any instant |
| `rider_assignments` | `uq_active_assignment_per_order UNIQUE (order_id) WHERE active = TRUE` | **Guarantees zero double active assignments per order** |
| `restaurants` & `riders` | `GIST ((ST_SetSRID(ST_MakePoint(lng, lat), 4326)::geography))` | PostGIS spatial indexing for geographic queries |
| `rider_offers` | `idx_rider_offers_pending_expiry (status, expires_at) WHERE status = 'PENDING'` | Fast 1-second sweep for expired 30s offers |
| `dispatch_jobs` | `idx_dispatch_jobs_status_retry (status, next_retry_at)` | Fast outbox polling for `QUEUED` and `EXHAUSTED` jobs |
