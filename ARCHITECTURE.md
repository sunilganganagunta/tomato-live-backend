# Tomato Live — System Architecture

## 1. Architectural Style: Modular Monolith with Async Workers

Tomato Live is structured as a **single deployable Spring Boot 3.5.16 modular monolith** (`com.tomatolive.*`) with strict package boundaries, PostgreSQL/PostGIS as the ACID source of truth, Redis for low-latency GEO indexing and asynchronous Redis Streams queueing, and independent `@Scheduled` background workers.

> **Runtime status:** This document describes the inspected source and configuration, not a currently running deployment. Java 25 tests and packaging passed; the Docker Linux engine was unavailable, so real PostgreSQL/PostGIS, Redis, and public behavior were not verified in the latest audit. The proposed Render Key Value service is Valkey 8 rather than the local Redis 7.4 image.

```mermaid
flowchart TB
    Clients["Clients: Customers, Restaurants, Riders, Payment Gateway"]
    Clients -->|"HTTPS / REST / SSE"| Security["CorrelationIdFilter -> JwtAuthenticationFilter -> RateLimitFilter"]
    Security --> Controllers["REST & SSE Controllers"]

    subgraph Monolith["Spring Boot 3 Modular Monolith (Java 25)"]
        Auth["auth (JWT, BCrypt, RBAC)"]
        Orders["order (State Machine, Idempotency)"]
        Payments["payment (HMAC-SHA256, Replay Guard)"]
        RiderLoc["rider (5s Ping, 60s Offline Sweep)"]
        Dispatch["dispatch (Engine, Stream Worker, Timeout Worker)"]
        Tracking["tracking (SSE Emitters, Dynamic ETA)"]
        Support["support (6 Backend Tools, Delay Classifier, LLM/Fallback)"]
        Ops["ops & eval (Health, Metrics, Eval Hook)"]
    end

    Controllers --> Monolith
    Orders -->|"AFTER_COMMIT Event"| RedisStream[("Redis Streams: tomatolive:dispatch:orders")]
    RedisStream -->|"Consumer Group: dispatch-workers"| Dispatch
    RiderLoc <-->|"GEOADD / GEORADIUS"| RedisGeo[("Redis GEO: tomatolive:riders:geo")]
    Dispatch -->|"Read Nearby Riders"| RedisGeo
    Monolith -->|"ACID TX, FOR UPDATE, Unique Constraints"| Postgres[("PostgreSQL 16 + PostGIS 3.4")]
    Tracking -->|"text/event-stream"| Clients
```

## 2. Module Inventory

| Module | Key Classes | Responsibility |
|---|---|---|
| `auth` | `AuthController`, `AuthService`, `JwtService`, `JwtAuthenticationFilter`, `SecurityConfig` | User registration/login, BCrypt hashing, JWT minting/validation, 4-role RBAC, configurable CORS |
| `customer` | `CustomerEntity`, `CustomerRepository` | Customer profile linked 1:1 to `users` |
| `restaurant` | `RestaurantEntity`, `RestaurantRepository` | Restaurant profile & coordinates (`lat`, `lng`, `is_open`) |
| `rider` | `RiderLocationController`, `RiderLocationService`, `RiderGeoService`, `RiderOfflineSweepJob` | 5-second coordinate ingestion, Redis GEO updates, selective DB history, 60-second offline expiry |
| `order` | `OrderController`, `OrderService`, `OrderStateMachine` | Idempotent `POST /api/orders`, transition validation, payment gate, cancellation rules |
| `payment` | `PaymentWebhookController`, `PaymentWebhookService` | Raw-body HMAC-SHA256 verification, timestamp tolerance, replay & duplicate guard |
| `dispatch` | `DispatchQueuePublisher`, `DispatchStreamWorker`, `DispatchEngineService`, `OfferManagementService`, `OfferTimeoutWorker` | Async Redis Streams queue, nearest-rider + batch + surge scoring, 30s expiring offers, atomic acceptance |
| `tracking` | `TrackingController`, `LiveTrackingService`, `EtaCalculationService` | Order-scoped `SseEmitter` registry, initial snapshot, live coordinates & Haversine/surge ETA |
| `support` | `SupportController`, `AiSupportService`, `SupportToolsService`, `DelayClassificationService` | 6 authorized backend tools, deterministic delay classification, LLM + grounded fallback |
| `eval` | `EvalActorsController`, `EvalActorsService` | Flag-guarded (`EVAL_ACTORS_ENABLED`) bulk actor provisioning for automated evaluation |
| `ops` | `OpsController`, `ProductionSecurityValidator` | Admin operational metrics, Redis/worker Actuator health indicator, production secret validation |
| `common` | `GlobalExceptionHandler`, `RateLimitFilter`, `CorrelationIdFilter`, `GeoUtils`, `HashUtils` | Standardized error JSON, token-bucket rate limiting, MDC correlation IDs, crypto/geo helpers |

## 3. Request Lifecycle Flow

```mermaid
sequenceDiagram
    participant C as Customer
    participant API as Tomato Live API
    participant PG as PostgreSQL
    participant RS as Redis Streams
    participant W as DispatchStreamWorker
    participant R as Rider

    C->>API: POST /api/orders (Idempotency-Key)
    API->>PG: Save Order (PLACED) + Payment (PENDING) + IdempotencyRecord
    API-->>C: 201 Created

    Note over API,PG: Payment Gateway Webhook
    API->>PG: Verify HMAC-SHA256 + Mark Order PAID
    API->>PG: Restaurant marks ACCEPTED -> READY + DispatchJob (QUEUED)
    API-->>RS: AFTER_COMMIT XADD orderId
    API-->>R: 200 OK (non-blocking)

    RS->>W: XREADGROUP dispatch-workers
    W->>PG: Lock order + Find nearby idle riders + Save PENDING offer (30s TTL)
    R->>API: GET /api/riders/{id}/offers
    R->>API: POST /api/riders/{id}/offers/{offerId}/accept
    API->>PG: FOR UPDATE (offer, order, rider) + Reserve capacity + Active assignment
    R->>API: POST /api/riders/{id}/location (5s pings)
    API-->>C: SSE event: rider_location / order_status / eta_update
```

## 4. Resilience & Fault Recovery Mechanisms

- **Outbox + Redis Streams Dual Safety:** Every `READY` transition writes a `dispatch_jobs` (`QUEUED`) row inside the same PostgreSQL transaction as the order state update. Even if Redis is temporarily paused or unreachable, `DispatchStreamWorker.recoverAndRetryJobs()` polls `QUEUED`/`EXHAUSTED` jobs from PostgreSQL and dispatches them as soon as Redis recovers.
- **Pending Entries List (PEL) Recovery:** Unacknowledged Redis Stream messages idle for `>= 15s` (e.g., worker crash mid-execution) are reclaimed via `XCLAIM`.
- **Graceful Shutdown:** `server.shutdown: graceful` with `30s` drain window lets in-flight HTTP/DB transactions finish cleanly before container exit.
- **SSE limitation:** Subscribers are held in application memory, the configured emitter timeout is 30 minutes, and no periodic heartbeat is implemented. Test proxy idle timeouts and reconnect behavior before relying on long-lived cloud streams.
- **Evaluation endpoint:** `/api/eval/actors` requires an `X-Eval-Secret`, is rate-limited per resolved client IP, and is disabled by default in production. Enabling it in production requires a unique 32-byte `EVAL_ACTORS_SECRET`.
- **SSE authentication:** Browser `EventSource` uses a short-lived HttpOnly JWT cookie scoped to one order's tracking path. The endpoint still enforces customer ownership/admin access; query-string JWTs are not accepted.
- **AI privacy:** Optional provider requests receive a minimized status/payment/ETA/delay-category context, not delivery addresses or exact rider coordinates. Exact-location questions use the deterministic local answer.
