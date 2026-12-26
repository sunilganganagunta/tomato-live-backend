# Tomato Live — Order Dispatch and Live Tracking Backend

An AI-assisted food delivery dispatch and live tracking backend built as a **modular monolith** with **Java 25**, **Spring Boot 3.5**, **PostgreSQL + PostGIS**, **Redis GEO + Redis Streams**, **Server-Sent Events (SSE)**, and tool-grounded customer support.

> **Verification & deployment status (26 December 2026):** Both frontend and backend are **LIVE** and verified (`94a5757`): React SPA on Vercel (`https://tomato-live-black.vercel.app`) wired via `VITE_API_BASE_URL` to the **Render Free Demo** (`$0/month` `singapore` Blueprint in [render.yaml](render.yaml): `https://tomato-live-api-g7vo.onrender.com`, PostgreSQL `16.16` + PostGIS, Valkey `8.1.13`), alongside complete local verification (`38/38` Surefire tests, `4/4` Testcontainers ITs, `5/5` frontend Vitest + Vite build, `8/8` Docker prod-contract checks, and **`200/200` assigned / `0` pending / `0` duplicates** on isolated `2.0 vCPU` `G1GC` & `SerialGC` benchmarks). See [docs/DEPLOYMENT_GUIDE.md](docs/DEPLOYMENT_GUIDE.md) and [docs/KNOWN_LIMITATIONS.md](docs/KNOWN_LIMITATIONS.md).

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
- **Security**: Stateless JWT (`jjwt`), BCrypt password hashing, raw-byte HMAC-SHA256 webhook verification, constant-time evaluation secret, bounded token-bucket rate limiting, trusted-proxy-aware client IP resolution
- **Realtime**: Server-Sent Events (`SseEmitter`) with 30-minute stream timeouts, `fetch` Bearer cross-origin streaming (`frontend/src/lib/sse.ts`), and HttpOnly cookie fallback
- **AI support**: Optional OpenAI-compatible tool-grounded provider with deterministic database-backed fallback (`source`, `llm_used`). Exact-location queries stay on the local deterministic path.
- **Testing & Docs**: JUnit 5, Mockito, Spring Boot Test (`38` Surefire tests including `CloudServiceUrlsTest`, `DispatchEngineServicePruningTest`, and `RiderOfflineSweepJobTest`), Testcontainers (`4` PostgreSQL/PostGIS & Redis ITs), OpenAPI 3 / Swagger UI (`/docs`)

---

## 4. Module Descriptions

| Module | Package | Responsibility |
|---|---|---|
| **Auth & Security** | `com.tomatolive.auth` | Registration, BCrypt login, JWT minting/parsing, RBAC (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), scoped HttpOnly SSE cookies |
| **Actors** | `com.tomatolive.customer`, `restaurant`, `rider` | Customer, restaurant, and rider profiles; Redis GEO indexing; 5s ping validation; 60s offline sweep |
| **Orders & State Machine** | `com.tomatolive.order` | Idempotent `POST /api/orders`, `OrderStateMachine`, cancellation rules, `AFTER_COMMIT` dispatch event publishing |
| **Payments** | `com.tomatolive.payment` | Raw-body HMAC-SHA256 verification (`X-Signature`), timestamp tolerance, replay protection, audit log |
| **Dispatch Engine** | `com.tomatolive.dispatch` | Redis Stream producer/consumer, distance + batch + surge scoring, 30s offers, atomic capacity reservation |
| **Live Tracking & ETA** | `com.tomatolive.tracking` | Per-order `SseEmitter` registry, initial snapshot, live `rider_location` / `order_status` / `eta_update` events |
| **AI Support** | `com.tomatolive.support` | `SupportToolsService` (6 authorized tools), `DelayClassificationService`, LLM + deterministic fallback |
| **Eval & Ops** | `com.tomatolive.eval`, `ops`, `common` | Shared-secret-protected `/api/eval/actors` hook, `/api/ops/metrics`, Actuator health indicator, bounded rate limiting |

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

## 7. Location Storage Strategy

- Every 5-second ping updates **Redis GEO** (`GEOADD tomatolive:riders:geo lng lat riderId`) and refreshes a 90s TTL seen key via pipelined execution in O(log N), while publishing live SSE location/ETA events outside database transactions.
- To avoid excessive PostgreSQL WAL `fsync()` contention under high-frequency polling, `riders` table syncs run via targeted JPQL updates on a 3-second / 100-meter cadence (always syncing explicit-timestamp pings immediately), and `rider_locations` history rows persist selectively (>= 60 seconds or >= 250 meters moved).
- `RiderOfflineSweepJob` marks silent riders (`> 60s`) offline in PostgreSQL, removes them from Redis GEO, and evicts their in-memory sync state.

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
| `POST` | `/api/orders/{id}/track-session` | CUSTOMER owner / ADMIN | Set a short-lived HttpOnly cookie for native browser `EventSource` |
| `POST` | `/api/payments/webhook` | `X-Signature` HMAC-SHA256 | Process payment webhook |
| `POST` | `/api/support/ask` | CUSTOMER owner / ADMIN | Tool-grounded AI support & delay diagnosis |
| `POST` | `/api/eval/actors` | `EVAL_ACTORS_ENABLED=true` + `X-Eval-Secret` | Provision test riders, restaurants, customers |
| `GET` | `/api/ops/metrics` | ADMIN | Active orders, online riders, surge ratio |

---

## 10. Local Setup, Docker, Testing & Simulator

### Prerequisites

- Java 25 LTS and Maven 3.9.9 or a compatible Maven 3.9 release.
- Docker Desktop with its Linux engine, when using the Compose setup.
- For manual service setup: PostgreSQL 16 with PostGIS and Redis 7.4.

### Start the complete local stack

On Windows PowerShell, copy the local template and edit it to use disposable development-only values. Do not copy production credentials into this file:

```powershell
Copy-Item .env.example .env
docker compose config --quiet
docker compose up --build
```

Compose starts PostgreSQL/PostGIS, Redis, and the Java 25 Spring Boot app. Flyway applies the schema migration during app startup. It uses named `pgdata` and `redisdata` volumes; stopping the stack does not remove them:

```powershell
docker compose stop
```

Do not use `docker compose down -v` or volume-pruning commands if you want to preserve existing local data. Actor provisioning is disabled by default in both Compose and `.env.example`. To use the evaluator hook locally, explicitly enable it and replace the example `EVAL_ACTORS_SECRET` with a separate local value; send it in `X-Eval-Secret`. Production keeps the hook disabled unless the deployment has a unique secret and an explicit need for it.

Once the app is running, local URLs are `http://localhost:8080/actuator/health`, `http://localhost:8080/docs`, and `http://localhost:8080/v3/api-docs`. These are local-only examples, not public URLs.

### Use externally started local services

Create a local Postgres database, enable PostGIS with `CREATE EXTENSION IF NOT EXISTS postgis;`, and start Redis 7.4. Set the following values in the current PowerShell process or your local environment file, then run `mvn spring-boot:run`. Keep credentials local and use only development data:

```powershell
$env:SPRING_PROFILES_ACTIVE = "local"
$env:DATABASE_URL = "jdbc:postgresql://localhost:<port>/<database>"
$env:DATABASE_USERNAME = "<local-user>"
$env:DATABASE_PASSWORD = "<local-password>"
$env:REDIS_HOST = "localhost"
$env:REDIS_PORT = "<redis-port>"
$env:REDIS_SSL = "false"
mvn spring-boot:run
```

The application requires a development JWT secret and webhook secret through the environment or local configuration; use non-production-only values and never commit them.

### Run automated tests

Select Java 25 and confirm `mvn -version` reports it before testing. The suite uses H2 and mocked Redis; it does not require the Docker engine and does not prove real PostgreSQL/PostGIS or Redis behavior.

```powershell
mvn -B clean test package
```

The opt-in real-infrastructure suite uses disposable Testcontainers for PostgreSQL/PostGIS and Redis. It binds random container ports to loopback only, uses a unique database and Redis instance, uses one authoritative container-backed datasource for JPA and Flyway, and pins Redis clients to the isolated container and database 15. It disables scheduled jobs, admin bootstrap, evaluator provisioning, dispatch workers, and external AI calls; it does not connect to the Compose services or their volumes. Run it only when Docker is available:

```powershell
mvn -B -Pintegration-test verify
```

### Optional load simulator

Run simulators against a disposable local or approved staging environment (`X-Eval-Secret` required when `EVAL_ACTORS_ENABLED=true`):

```bash
# Python simulator
python scripts/simulate-load.py --base-url http://localhost:8080 --orders 200 --riders 100 --eval-secret "$EVAL_ACTORS_SECRET"
python scripts/simulate-load.py --base-url http://localhost:8080 --stress --eval-secret "$EVAL_ACTORS_SECRET"

# Zero-dependency Java 25 simulator
java scripts/LoadSimulator.java --base-url http://localhost:8080 --orders 200 --riders 100 --eval-secret "$EVAL_ACTORS_SECRET"
java scripts/LoadSimulator.java --base-url http://localhost:8080 --stress --eval-secret "$EVAL_ACTORS_SECRET"
```

> **Verified Container & Cloud-Target Benchmark Validation (25–26 December 2026):** On the latest code, `38/38` Maven Surefire tests, `4/4` Testcontainers PostGIS `16.4` + Redis `7.4` integration tests, `5/5` frontend Vitest tests + `vite build`, production-profile Docker contract/security checks (authoritative pricing, idempotency, HMAC forgery/replay rejection, 4s smoke offer timeout/reassignment, 13-event SSE stream, grounded AI fallback, offline sweep), and isolated `200`-order / `100`-rider production-profile container runs all passed:
> - **Primary (`2.0 vCPU / 1 GiB`, `DB_POOL_MAX=15`, `-Xms256m -Xmx640m -XX:+UseG1GC`):** **`200/200` created & `DELIVERED`**, **`200/200` assigned**, `0` pending, `0` failed, `0` conflicts, **`0` duplicate assignments**, **`0` capacity violations**, `0` Hikari timeouts, `0` errors, Redis `lag=0`/`pending=0`; Avg **`27.99 s`**, P95 **`36.55 s`**, Max `39.60 s`, Elapsed `89.56 s`, RSS `521–575.6 MiB`.
> - **SerialGC comparison (`2.0 vCPU / 1 GiB`, `DB_POOL_MAX=12`, `-Xms256m -Xmx640m -XX:+UseSerialGC`):** **`200/200` assigned**, `0` pending, `0` duplicates/violations, `0` Hikari timeouts, `0` errors, Redis `lag=0`/`pending=0`; Avg `29.33 s`, P95 `37.23 s`, Elapsed `109.95 s`, lower RSS `447.4–479.4 MiB`.
> - Note: Under `0.5–1.0 vCPU` container quotas, unthrottled 100-thread `0.4s` simulator loops saturate CPU (`99%–100%`), triggering Linux CFS throttling while holding Hikari slots (`57–139` assigned before the 35s drain cutoff, `0` duplicates/violations). Allocate `2.0 vCPU / 1 GiB` for synthetic high-concurrency evaluation bursts.

### Documentation & Screenshots Index

- [Architecture Guide](ARCHITECTURE.md) | [API Documentation](docs/API_DOCUMENTATION.md) | [Database Schema](docs/DATABASE_SCHEMA.md)
- [Dispatch Algorithm](docs/DISPATCH_ALGORITHM.md) | [Deployment Guide](docs/DEPLOYMENT_GUIDE.md) | [Testing Report](docs/TESTING_REPORT.md)
- [Evaluation Checklist](docs/EVALUATION_CHECKLIST.md) | [20-Minute Walkthrough](docs/WALKTHROUGH.md) | [Presentation (12 Slides)](docs/PRESENTATION.md)
- [Interview Q&A](docs/INTERVIEW_QUESTIONS.md) | [Demo Checklist](docs/DEMO_CHECKLIST.md) | [Hackathon Submission](HACKATHON_SUBMISSION.md)
- [Live Test Report](docs/LIVE_TEST_REPORT.md) | [Known Limitations](docs/KNOWN_LIMITATIONS.md)

![Swagger UI](docs/screenshots/02_swagger_docs.png)
![Actuator Health](docs/screenshots/03_health_endpoint.png)
![Historical stress-test screenshot, not current validation evidence](docs/screenshots/12_stress_test_results.png)

### Public Deployment (Live Render Free Demo + Vercel)

- **Live Frontend (Vercel Hobby, `$0/month`):** `https://tomato-live-black.vercel.app` (`VITE_API_BASE_URL=https://tomato-live-api-g7vo.onrender.com`)
- **Live Backend API (Render Free Web Service, `$0/month`):** `https://tomato-live-api-g7vo.onrender.com`
- **Live Swagger UI / OpenAPI / Health:** `https://tomato-live-api-g7vo.onrender.com/docs`, `https://tomato-live-api-g7vo.onrender.com/v3/api-docs`, `https://tomato-live-api-g7vo.onrender.com/actuator/health`

Deployed Render Blueprint ([render.yaml](render.yaml), `singapore`, `$0/month` Free tier):
- **Unified Backend API & Worker (`tomato-live-api`)**: Render Docker Web Service (`plan: free`, `singapore`, `512 MB` RAM limit, `0.15` CPU limit, binds `0.0.0.0:$PORT`, `/actuator/health`, `EVAL_ACTORS_ENABLED=false`, `DISPATCH_WORKER_ENABLED=true`, `CORS_ALLOWED_ORIGINS=https://tomato-live-black.vercel.app`) running HTTP/SSE alongside `DispatchStreamWorker`, `OfferTimeoutWorker`, and `RiderOfflineSweepJob` in one JVM
- **PostgreSQL + PostGIS (`tomato-live-postgres`)**: Render Managed PostgreSQL `16.16` (`plan: free`, `singapore`, `256 MB` RAM, `1 GB` fixed SSD, `100` conns, private `ipAllowList: []`, **expires 30 days after creation**)
- **Redis GEO + Streams (`tomato-live-redis`)**: Render Key Value — Valkey `8.1.13` (`plan: free`, `singapore`, `25 MB` RAM, `50` conns, `noeviction`, `persistenceMode: off`, private `ipAllowList: []`)

Live verification confirmed `API: UP`, Vercel CORS, `403` on `/api/eval/actors` and `ADMIN` signup, customer/restaurant/rider auth, menu + idempotent order (`201/201/409`, 10x concurrent idempotency race `10x201 -> 1 order`), `409 PAYMENT_REQUIRED`, `401` on missing/forged/stale webhook HMACs, rider Redis GEO location pings, grounded `deterministic_grounded` AI support, cross-origin live HTTPS SSE (`order_status`, `eta_update`, `CANCELLED`), and responsive mobile UI (`390x844`). Signed payment (`POST /api/payments/webhook`) and post-payment dispatch (`ACCEPTED -> READY -> DELIVERED`) were verified locally in Docker (`verify_prod_contract.sh` + `200/200` benchmarks); live Render uses a private Render-generated `PAYMENT_WEBHOOK_SECRET` requiring owner-held secret execution via `verify_public_cloud.sh`.

See [docs/DEPLOYMENT_GUIDE.md](docs/DEPLOYMENT_GUIDE.md) and [docs/KNOWN_LIMITATIONS.md](docs/KNOWN_LIMITATIONS.md) for Free-tier behavior (15-minute idle spin-down pausing background workers and closing SSE until woken, `~203 s` cold container boot, 30-day Postgres expiration, volatile in-memory Key Value with Postgres outbox/fallback recovery), optional Always-On Paid Topologies (`~$23.30–$61.30/mo`), and security controls. **Production deployments keep `EVAL_ACTORS_ENABLED=false` and store CSPRNG-generated `JWT_SECRET` and `PAYMENT_WEBHOOK_SECRET` values in Render environment secrets**; `EVAL_ACTORS_ENABLED=true` and local test webhook keys are strictly for isolated local/Docker evaluation runs only.

---

## 11. Example Curl Flows

```bash
# 1. Provision actors only in an explicitly enabled evaluation environment
curl -X POST http://localhost:8080/api/eval/actors \
  -H "X-Eval-Secret: $EVAL_ACTORS_SECRET" \
  -H "Content-Type: application/json" \
  -d '{"riders":5,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}'

# 2. Create a menu item with the restaurant owner's token
curl -X POST http://localhost:8080/api/restaurants/$REST_ID/menu \
  -H "Authorization: Bearer $RESTAURANT_TOKEN" \
  -H "Content-Type: application/json" \
  -d '{"name":"Pizza","description":"Example menu item","price":250,"available":true}'
# Save the returned id as MENU_ITEM_ID.

# 3. Create order with Idempotency-Key; the server determines the price
curl -X POST http://localhost:8080/api/orders \
  -H "Authorization: Bearer $CUSTOMER_TOKEN" \
  -H "Idempotency-Key: order-001" \
  -H "Content-Type: application/json" \
  -d '{"restaurant_id":"'$REST_ID'","items":[{"menu_item_id":"'$MENU_ITEM_ID'","quantity":1}],"delivery_lat":12.975,"delivery_lng":77.599}'

# 4. For curl, an ordinary customer JWT can authenticate SSE directly
curl -N -H "Authorization: Bearer $CUSTOMER_TOKEN" http://localhost:8080/api/orders/$ORDER_ID/track
```

For native browser `EventSource`, first call `POST /api/orders/{id}/track-session` with the customer Bearer token. The server sets a short-lived, order-scoped, HttpOnly cookie; then open `new EventSource('/api/orders/{id}/track')`. The cookie is Secure in the production profile and uses `SameSite=Strict`; use a same-origin frontend/API arrangement (for example, reverse-proxy the API under the frontend origin).

---

## 12. Environment Variables Reference

See [.env.example](.env.example) for the variable names (`DATABASE_URL`, `REDIS_HOST`, `JWT_SECRET`, `PAYMENT_WEBHOOK_SECRET`, `EVAL_ACTORS_ENABLED`, `EVAL_ACTORS_SECRET`, `TRUSTED_PROXY_CIDRS`, `TRACKING_COOKIE_SECURE`, `DISPATCH_OFFER_TTL_SECONDS`, `AI_API_KEY`). Never put real values in Git.

---

## 13. Known Limitations & Future Improvements

- **Local Test Profile**: Ordinary JUnit tests use H2 (`MODE=PostgreSQL`) + mocked `StringRedisTemplate`; opt-in PostgreSQL/PostGIS + Redis integration tests use disposable Testcontainers via `mvn -B -Pintegration-test verify`.
- **Traffic API**: ETA uses deterministic Haversine distance + surge multiplier rather than a paid external routing API (e.g., Google Maps/OSRM), which can be plugged into `EtaCalculationService`.
- **Future**: Multi-worker horizontal scaling with Redis Cluster and dedicated read replicas for analytics.
- **Rate limiting**: Anonymous client IPs use `X-Forwarded-For` only when the immediate peer is in `TRUSTED_PROXY_CIDRS`; configure the proxy to append/sanitize this chain. In-memory limits and their 10,000-key bound are per application instance, not a distributed quota.
- **Evaluation endpoint**: Requires `EVAL_ACTORS_ENABLED=true` and a private `X-Eval-Secret` (`>= 32` characters); it also has an IP-based rate limit. Keep `EVAL_ACTORS_ENABLED=false` in production and reserve evaluation fixtures strictly for isolated local or disposable test runs.
- **AI privacy**: Optional LLM requests include only status/payment state, ETA method/minutes, and delay category. Exact-location questions use the local deterministic answer. Credentials and common personal data in question text are redacted; the external-provider path remains unverified.
