# Tomato Live — Order Dispatch and Live Tracking Backend

A production-style, AI-first food delivery dispatch and live tracking backend built as a **modular monolith** with **Java 25**, **Spring Boot 3.5**, **PostgreSQL + PostGIS**, **Redis GEO + Redis Streams**, **Server-Sent Events (SSE)**, and **tool-grounded AI customer support**.

---

## 1. Problem Statement & Solution Overview

Real-time food delivery backends must handle four hard engineering problems simultaneously:
1. **Strict State Integrity**: Orders cannot skip states or be accepted before payment verification; duplicate order submissions must be idempotent.
2. **High-Frequency GPS Ingestion**: Riders send coordinates every ~5 seconds; writing every ping to PostgreSQL creates excessive I/O, while riders silent for >60 seconds must automatically go offline.
3. **Zero-Double-Assignment Concurrent Dispatch**: Hundreds of orders becoming `READY` concurrently must be dispatched asynchronously to nearby eligible riders with 30-second expiring offers, atomic rider capacity enforcement, and zero double assignments.
4. **Live Tracking & Grounded AI Support**: Customers need real-time SSE location/status/ETA streams and support answers based on authorized backend data. Optional LLM-generated text is not guaranteed to be factually correct; the backend also provides a deterministic fallback.

---

## 2. Architecture Diagram

```mermaid
flowchart LR
    Client["Customers / Restaurants / Riders / Payment Gateway"] --> Filter["CorrelationId + JWT + RateLimit Filters"]
    Filter --> API["Spring Boot Modular Monolith REST + SSE API"]
    API --> PG["PostgreSQL + PostGIS (Source of Truth, Locks & Constraints)"]
    API --> RedisGeo["Redis GEO (5s Rider Pings + Nearest Lookup)"]
    API -- "AFTER_COMMIT (Order READY)" --> RedisStream["Redis Streams (tomatolive:dispatch:orders)"]
    RedisStream --> Worker["DispatchStreamWorker (Consumer Group + PEL Recovery)"]
    Timeout["OfferTimeoutWorker (30s Expiry)"] --> PG
    Timeout --> RedisStream
    Worker --> PG
    Worker --> RedisGeo
    API --> SSE["LiveTrackingService (SSE Streams + ETA)"]
    API --> AI["AiSupportService (6 Backend Tools + Deterministic Fallback)"]
```

---

## 3. Technology Stack

- **Runtime & Framework**: Java 25, Spring Boot 3.5.16, Spring Web, Spring Security, Spring Data JPA, Bean Validation, Spring Actuator
- **Database & Spatial**: PostgreSQL 16 + PostGIS 3.4, Flyway migrations (`V1__init_schema.sql`), HikariCP connection pooling
- **Caching, GEO & Queueing**: Redis 7.4 (Redis GEO for live rider coordinates, Redis Streams with Consumer Groups & DLQ for async dispatch)
- **Security**: Stateless JWT (`jjwt`), BCrypt password hashing, HMAC-SHA256 raw-body webhook verification with constant-time comparison, Token-Bucket rate limiting
- **Realtime**: Server-Sent Events (`SseEmitter`) with virtual-thread initial state delivery
- **AI**: Configurable OpenAI-compatible tool-grounded support with deterministic database-backed fallback
- **Testing & Docs**: JUnit 5, Spring Boot Test, H2 PostgreSQL-mode test suite, OpenAPI 3 / Swagger UI (`/docs`)

---

## 4. Module Descriptions

| Module | Package | Responsibility |
|---|---|---|
| **Auth & Security** | `com.tomatolive.auth` | Registration, BCrypt login, JWT minting/parsing, RBAC (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), async SSE security config |
| **Actors** | `com.tomatolive.customer`, `restaurant`, `rider` | Customer, restaurant, and rider profiles; Redis GEO indexing; 5s ping validation; 60s offline sweep |
| **Orders & State Machine** | `com.tomatolive.order` | Idempotent `POST /api/orders`, `OrderStateMachine`, cancellation rules, `AFTER_COMMIT` dispatch event publishing |
| **Payments** | `com.tomatolive.payment` | Raw-body HMAC-SHA256 verification (`X-Signature`), timestamp tolerance, replay protection, audit log |
| **Dispatch Engine** | `com.tomatolive.dispatch` | Redis Stream producer/consumer, distance + batch + surge scoring, 30s offers, atomic capacity reservation |
| **Live Tracking & ETA** | `com.tomatolive.tracking` | Per-order `SseEmitter` registry, initial snapshot, live `rider_location` / `order_status` / `eta_update` events |
| **AI Support** | `com.tomatolive.support` | `SupportToolsService` (6 authorized tools), `DelayClassificationService`, LLM + deterministic fallback |
| **Eval & Ops** | `com.tomatolive.eval`, `ops`, `common` | `/api/eval/actors` hook, `/api/ops/metrics`, Actuator health indicator, correlation IDs, rate limiting |

---

## 5. Database ER Diagram

```mermaid
erDiagram
    roles ||--o{ users : assigns
    users ||--o| customers : has
    users ||--o| restaurants : has
    users ||--o| riders : has
    customers ||--o{ orders : places
    restaurants ||--o{ orders : fulfills
    riders ||--o{ orders : assigned_to
    orders ||--|{ order_items : contains
    orders ||--|| payments : has
    orders ||--o{ payment_webhook_events : references
    customers ||--o{ idempotency_records : scopes
    riders ||--o{ rider_locations : selective_history
    orders ||--o| dispatch_jobs : tracks
    orders ||--o{ rider_offers : generates
    riders ||--o{ rider_offers : receives
    orders ||--o{ rider_assignments : assigns
    riders ||--o{ rider_assignments : accepts
    orders ||--o{ order_tracking_events : logs
    orders ||--o{ delay_classifications : diagnoses
```

---

## 6. Dispatch Algorithm & Concurrency Safety

### Asynchronous Dispatch Flow
1. Restaurant marks order `READY` (`POST /api/orders/{id}/status`).
2. `OrderService` persists `status = READY` and a `dispatch_jobs` outbox row (`QUEUED`) in PostgreSQL and returns `200 OK` immediately.
3. `@TransactionalEventListener(phase = AFTER_COMMIT)` publishes `{orderId}` to Redis Stream `tomatolive:dispatch:orders`.
4. `DispatchStreamWorker` consumes the message via Consumer Group `dispatch-workers`, locks the `orders` and `dispatch_jobs` rows (`FOR UPDATE`), and verifies no `PENDING` offer or active assignment already exists.
5. `DispatchEngineService` queries `RiderGeoService.findNearestRiders(...)`, filters out offline (`lastSeenAt < now - 60s`), busy/at-capacity, and previously rejected/expired riders, evaluates batch compatibility (**Bonus 1**) and surge demand-to-rider scoring (**Bonus 2**), and creates a 30-second `PENDING` `rider_offers` record.
6. `OfferTimeoutWorker` runs every 1s with `FOR UPDATE SKIP LOCKED`, expires offers past `expires_at`, and re-enqueues the order for the next rider.

### Why Double Assignments & Capacity Violations Are Impossible
- **Row-level locking**: `OfferManagementService.acceptOffer` locks the `rider_offers` row (`FOR UPDATE`), then `orders` row (`FOR UPDATE`), then `riders` row (`FOR UPDATE`).
- **Atomic capacity reservation**: `UPDATE riders SET active_order_count = active_order_count + 1 WHERE id = :riderId AND active_order_count < capacity` + DB `CHECK (active_order_count >= 0 AND active_order_count <= capacity)`.
- **Unique active assignment constraint**: PostgreSQL partial unique index `uq_active_assignment_per_order ON rider_assignments (order_id) WHERE active = TRUE`.
- **Timeout vs. Acceptance race**: Both `OfferTimeoutWorker` and `acceptOffer` lock the exact same `rider_offers` row (`FOR UPDATE`), strictly serializing them. Late acceptance throws `409 OFFER_EXPIRED`.

---

## 7. Location Storage Strategy (50,000 Orders/Day)

- Every 5-second ping updates **Redis GEO** (`GEOADD tomatolive:riders:geo lng lat riderId`) in O(log N) and refreshes a 90s TTL seen key.
- `rider_locations` history rows are written **selectively** (only when >= 60 seconds elapsed or >= 250 meters moved), avoiding millions of redundant append-only rows per day.
- `RiderOfflineSweepJob` marks silent riders (`> 60s`) offline and removes them from Redis GEO.

---

## 8. Payment Webhook Verification & AI Support

- **Webhook (`POST /api/payments/webhook`)**: Reads exact raw `byte[]` body, verifies `X-Signature: t=<unix>,v1=<hex>` using `HMAC-SHA256(PAYMENT_WEBHOOK_SECRET, "<t>.<raw_body>")` with constant-time comparison, enforces timestamp tolerance (`300s`), validates `order_id` and `amount`, and deduplicates `event_id` in `payment_webhook_events`.
- **AI Support (`POST /api/support/ask`)**: Runs 6 customer-scoped tools (`getOrderDetails`, `getOrderStatus`, `getRiderLocation`, `getOrderETA`, `getOrderTimeline`, `classifyDelayReason`). When `AI_API_KEY` is configured, an LLM formats the grounded tool outputs; when unavailable, a deterministic rule engine answers strictly from verified DB/Redis state.

When `AI_API_KEY` is configured, the customer question and gathered order context are sent to the configured LLM provider. That context can include a delivery address and rider coordinates. Review privacy, consent, and provider-retention requirements before enabling it. The returned free-text answer is model-generated; use the structured backend fields as the authoritative status and ETA.
- **ETA Calculation**: Uses `avgSpeedKmh` (default `25.0 km/h`) over Haversine distance (`rider -> restaurant -> customer` before pickup; `rider -> customer` after pickup), remaining prep time, and a 1.15x surge buffer when active demand exceeds `SURGE_DEMAND_RATIO_THRESHOLD`.

---

## 9. API Endpoints & Swagger

- Swagger UI: `/docs` (OpenAPI spec at `/v3/api-docs`)
- Health Check: `/actuator/health`

| Method | Endpoint | Auth / Role | Purpose |
|---|---|---|---|
| `POST` | `/api/auth/register` | Public | Register CUSTOMER, RESTAURANT, or RIDER |
| `POST` | `/api/auth/login` | Public | Obtain JWT token |
| `POST` | `/api/orders` | CUSTOMER (`Idempotency-Key`) | Create order idempotently |
| `GET` | `/api/orders/{id}` | Owner / Assigned Rider / ADMIN | Fetch order details |
| `POST` | `/api/orders/{id}/status` | Role-gated state machine | Transition status (`ACCEPTED`, `READY`, `PICKED_UP`, `DELIVERED`, `CANCELLED`) |
| `POST` | `/api/riders/{id}/location` | RIDER owner / ADMIN | Update live GPS coordinates |
| `GET` | `/api/riders/{id}/offers` | RIDER owner / ADMIN | List active pending offers |
| `POST` | `/api/riders/{id}/offers/{offerId}/accept` | RIDER owner / ADMIN | Accept offer atomically |
| `POST` | `/api/riders/{id}/offers/{offerId}/reject` | RIDER owner / ADMIN | Reject offer and re-dispatch |
| `GET` | `/api/orders/{id}/track` | CUSTOMER owner / ADMIN | SSE live status, coordinates, ETA stream |
| `POST` | `/api/payments/webhook` | `X-Signature` HMAC-SHA256 | Process payment webhook |
| `POST` | `/api/support/ask` | CUSTOMER owner / ADMIN | Tool-grounded AI support & delay diagnosis |
| `POST` | `/api/eval/actors` | `EVAL_ACTORS_ENABLED=true` | Provision test riders, restaurants, customers |
| `GET` | `/api/ops/metrics` | ADMIN | Active orders, online riders, surge ratio |

---

## 10. Local Setup, Docker, Testing & Simulator

### Run with Docker Compose
```bash
docker compose up --build
```
API runs at `http://localhost:8080`, Swagger UI at `http://localhost:8080/docs`.

### Run Automated Tests
Use Java 25 and confirm `mvn -version` reports Java 25; Maven uses the JDK selected by `JAVA_HOME`/`PATH`.

```bash
mvn -B clean test
```

### Run Load Simulator (200 orders or 300-order stress mode)
```bash
# Python simulator
python scripts/simulate-load.py --base-url http://localhost:8080 --orders 200 --riders 100
python scripts/simulate-load.py --base-url http://localhost:8080 --stress

# Zero-dependency Java 25 simulator
java scripts/LoadSimulator.java --base-url http://localhost:8080 --orders 200 --riders 100
java scripts/LoadSimulator.java --base-url http://localhost:8080 --stress
```

### Previously Recorded Load & Stress-Test Results (Real PostgreSQL 16/PostGIS + Redis 7.4)

| Scenario | Created / READY | Assigned / Delivered | Pending / Expired / DLQ | Avg / P95 / Max Latency | Duplicate Assignments | Capacity Violations |
|---|---:|---:|---:|---:|---:|---:|
| **100 orders / 100 riders** | 100 / 100 | 100 / 100 | 0 / 0 / 0 | 14.69 s / 21.60 s / 22.04 s | **0** | **0** |
| **200 orders / 100 riders** | 200 / 200 | 200 / 200 | 0 / 0 / 0 | 6.06 s / 10.88 s / 11.56 s | **0** | **0** |
| **300 orders / 100 riders** | 300 / 300 | 300 / 300 | 0 / 0 / 0 | 5.29 s / 8.48 s / 9.13 s | **0** | **0** |

See [docs/TESTING_REPORT.md](docs/TESTING_REPORT.md) for full details (including simultaneous accept races, duplicate Redis events, 30s expiry reassignment, worker restart, and Redis pause/unpause recovery).

> These load figures are historical results from an earlier Docker-enabled run. They were not rerun in the Java 25 validation; the local Docker Engine was unavailable. The verified current checks are the Java 25 Maven test and package runs in [docs/TESTING_REPORT.md](docs/TESTING_REPORT.md).

### Documentation & Screenshots Index

- [Architecture Guide](ARCHITECTURE.md) | [API Documentation](docs/API_DOCUMENTATION.md) | [Database Schema](docs/DATABASE_SCHEMA.md)
- [Dispatch Algorithm](docs/DISPATCH_ALGORITHM.md) | [Deployment Guide](docs/DEPLOYMENT_GUIDE.md) | [Testing Report](docs/TESTING_REPORT.md)
- [Evaluation Checklist](docs/EVALUATION_CHECKLIST.md) | [Walkthrough](docs/WALKTHROUGH.md) | [Presentation (12 Slides)](docs/PRESENTATION.md)
- [Interview Q&A (60+)](docs/INTERVIEW_QUESTIONS.md) | [Demo Script](docs/DEMO_SCRIPT.md) | [Submission Materials](docs/SUBMISSION_MATERIALS.md)

![Swagger UI](docs/screenshots/02_swagger_docs.png)
![Actuator Health](docs/screenshots/03_health_endpoint.png)
![Stress Test Results](docs/screenshots/12_stress_test_results.png)

### Deployment to Managed Cloud Hosting (Railway / Render / Fly.io)

1. Provision **PostgreSQL 16 with PostGIS** (`CREATE EXTENSION IF NOT EXISTS postgis;`) and **Redis 7** (enable `REDIS_SSL=true` if your provider requires TLS).
2. Deploy the container directly from [Dockerfile](Dockerfile) (`PORT` is automatically bound via `-Dserver.port=${PORT:-8080}`). Both the HTTP/SSE API and background workers (`DispatchStreamWorker`, `OfferTimeoutWorker`, `RiderOfflineSweepJob`) run in the same container when `DISPATCH_WORKER_ENABLED=true`.
3. Configure these environment variables in your hosting dashboard (never commit `.env` or secrets):
   - `SPRING_PROFILES_ACTIVE=production`
   - `DATABASE_URL=jdbc:postgresql://<HOST>:<PORT>/<DB>?sslmode=require`
   - `DATABASE_USERNAME=<USER>`
   - `DATABASE_PASSWORD=<PASSWORD>`
   - `REDIS_HOST=<HOST>`
   - `REDIS_PORT=<PORT>`
   - `REDIS_PASSWORD=<PASSWORD>`
   - `REDIS_SSL=true` (or `false` if non-TLS internal network)
   - `JWT_SECRET=<64-char-hex-secret>` (generate this in the host dashboard; never commit it)
   - `PAYMENT_WEBHOOK_SECRET=<evaluator-provided-test-secret>` only if the Round 2 evaluator requires it. `ProductionSecurityValidator` allows the published test value only while `EVAL_ACTORS_ENABLED=true`.
   - `EVAL_ACTORS_ENABLED=true` until 31 January 2027, then set it back to `false`
   - `DISPATCH_WORKER_ENABLED=true`
   - `AI_API_KEY=<optional-llm-key>` (when unset, AI support uses `deterministic_grounded` mode with `llm_used=false`)
   > **Public-deployment warning:** when enabled, `/api/eval/actors` is unauthenticated and is not covered by the application rate limiter; one request can create up to 1,200 actors and return their JWTs. Enable it only when the evaluator requires it, and disable or restrict it for general public use. The published evaluation webhook key is not suitable for real payment notifications; configure a unique webhook secret before connecting a live provider.
4. Verify after deployment:
   - `GET /actuator/health` returns `{"status":"UP", ...}`
   - `GET /docs` renders Swagger UI
   - `GET /api/orders/{id}/track` streams `text/event-stream` without proxy buffering

---

## 11. Example Curl Flows

```bash
# 1. Provision actors (when EVAL_ACTORS_ENABLED=true)
curl -X POST http://localhost:8080/api/eval/actors \
  -H "Content-Type: application/json" \
  -d '{"riders":5,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}'

# 2. Create order with Idempotency-Key
curl -X POST http://localhost:8080/api/orders \
  -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  -H "Idempotency-Key: order-001" \
  -H "Content-Type: application/json" \
  -d '{"restaurant_id":"'$REST_ID'","items":[{"name":"Pizza","quantity":1,"unit_price":250}],"delivery_lat":12.975,"delivery_lng":77.599}'

# 3. Subscribe to SSE live tracking
curl -N -H "Authorization: Bearer $CUSTOMER_TOKEN" http://localhost:8080/api/orders/$ORDER_ID/track
```

---

## 12. Environment Variables Reference

See [.env.example](.env.example) for the full list (`DATABASE_URL`, `REDIS_HOST`, `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET`, `EVAL_ACTORS_ENABLED`, `DISPATCH_OFFER_TTL_SECONDS`, `AI_API_KEY`).

---

## 13. Known Limitations & Future Improvements

- **Local Test Profile**: Automated JUnit tests use H2 (`MODE=PostgreSQL`) + mocked `StringRedisTemplate` when Docker is inactive; full PostgreSQL/PostGIS + Redis Streams verification should be run against `docker compose up` or managed cloud PostgreSQL + Redis.
- **Traffic API**: ETA uses deterministic Haversine distance + surge multiplier rather than a paid external routing API (e.g., Google Maps/OSRM), which can be plugged into `EtaCalculationService`.
- **Future**: Multi-worker horizontal scaling with Redis Cluster and dedicated read replicas for analytics.
