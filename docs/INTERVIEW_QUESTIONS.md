# Tomato Live — 60+ Project-Specific Interview Questions & Preparation Guide

---

## Quick Pitches

### 2-Minute Introduction
> "I built **Tomato Live**, an order dispatch and live tracking backend in **Java 25 and Spring Boot 3**, backed by **PostgreSQL with PostGIS** and **Redis**. The hardest engineering problems in food delivery are preventing duplicate orders, avoiding double rider assignments under concurrency, handling 5-second rider GPS pings without melting the database, and keeping AI customer support grounded in backend state. In Tomato Live, marking an order `READY` returns immediately and enqueues a job to **Redis Streams**. Background workers look up nearby online riders in **Redis GEO**, fan out 30-second expiring offers fairly, and use **PostgreSQL row-level locks (`FOR UPDATE`)**, atomic conditional capacity updates, and partial unique indexes as the final source of truth. Customers track live coordinates and dynamic ETA via **Server-Sent Events (SSE)**, payments are protected with **raw-body HMAC-SHA256** and replay checks, and AI support uses six authorized backend tools with a deterministic fallback."

### 5-Minute Technical Explanation
1. **Architecture:** Modular monolith (`auth`, `order`, `payment`, `rider`, `dispatch`, `tracking`, `support`, `ops`) — single deployable JAR/Docker image with independent `@Scheduled` workers (`DispatchStreamWorker`, `OfferTimeoutWorker`, `RiderOfflineSweepJob`).
2. **Order Integrity:** `POST /api/orders` requires `Idempotency-Key`, hashes the payload (`SHA-256`), and uses a unique DB constraint `(customer_id, idempotency_key)` + `PROPAGATION_REQUIRES_NEW` to handle concurrent duplicate requests safely. `OrderStateMachine` blocks `ACCEPTED` until `payment_status == PAID`.
3. **High-Frequency GPS & Async Dispatch:** 5-second rider pings write to Redis GEO (`O(log N)`) and only snapshot to `rider_locations` every 60s or 250m. `DispatchEngineService` checks `(activeOrderCount + pendingOffers) < capacity` to prevent head-of-line offer flooding across 100+ riders.
4. **Concurrency & Fault Tolerance:** `OfferManagementService.acceptOffer` locks offer -> order -> rider (`FOR UPDATE`), reserves capacity atomically, and commits a unique active assignment. Dual outbox (`dispatch_jobs` table + Redis Streams PEL `XCLAIM`) guarantees recovery across worker restarts or temporary Redis outages.
5. **Realtime, Payments & AI:** Order-scoped `SseEmitter` streams, raw `byte[]` HMAC-SHA256 webhook verification with 300s tolerance, and `SupportToolsService` + `DelayClassificationService` with explicit `llm_used` tracking.

---

## 62 Project-Specific Interview Questions & Answers

### Java & Spring Boot (Q1–Q8)
1. **Why Java 25 for Tomato Live?**
   *Simple:* Java 25 is the latest LTS release and gives records for immutable DTOs, switch expressions, virtual threads, and newer runtime improvements.
   *Code:* `OrderDtos.java` uses Java records (`OrderResponse`), and `LiveTrackingService` uses `Executors.newVirtualThreadPerTaskExecutor()` for non-blocking initial SSE delivery.  
   *Example:* Sending initial SSE state concurrently without creating heavy OS threads. *Follow-up:* When do virtual threads pin? Inside `synchronized` blocks doing blocking I/O.
2. **Why a modular monolith instead of microservices?**  
   *Simple:* One deployable unit avoids network latency and distributed transactions while keeping clean module boundaries.  
   *Code:* Separate packages under `com.tomatolive.*` (`auth`, `order`, `dispatch`, `tracking`, `support`).  
   *Follow-up:* How would you extract `dispatch` later? It already communicates via `OrderReadyEvent` + Redis Streams.
3. **Why `open-in-view: false` in `application.yml`?**  
   *Simple:* Prevents accidental lazy SQL queries during JSON serialization after the service transaction closes.  
   *Code:* `spring.jpa.open-in-view: false` in `application.yml`, forcing explicit loading inside `@Transactional` methods.
4. **What does `server.shutdown: graceful` do?**  
   *Simple:* Lets active HTTP requests finish (up to `30s`) on `SIGTERM` instead of dropping connections mid-transaction.  
   *Code:* `application.yml` lines 3 & 9.
5. **How does `GlobalExceptionHandler` keep API errors consistent?**  
   *Simple:* `@RestControllerAdvice` catches domain `ApiException`, validation errors, and DB conflicts, returning `{success: false, error: {code, message}, timestamp}`.  
   *Code:* `com.tomatolive.common.exception.GlobalExceptionHandler`.
6. **Why did you use `BigDecimal` instead of `double` for money?**  
   *Simple:* Floating-point `double` has binary rounding errors (`0.1 + 0.2 != 0.3`), while `BigDecimal` is exact.  
   *Code:* `OrderEntity.total` (`NUMERIC(12, 2)`), `PaymentEntity.amount`.
7. **What is `@TransactionalEventListener(phase = AFTER_COMMIT)` solving?**  
   *Simple:* Ensures we only push to Redis Streams after PostgreSQL commits the `READY` order.  
   *Code:* `DispatchQueuePublisher.onOrderReady`. *Follow-up:* What if Redis is down right after commit? `DispatchStreamWorker` recovers from `dispatch_jobs`.
8. **How does `ProductionSecurityValidator` protect cloud deployments?**  
   *Simple:* Runs at startup (`@PostConstruct`) and crashes boot if the `production` profile uses local dev or placeholder secrets.  
   *Code:* `com.tomatolive.config.ProductionSecurityValidator`.

### REST APIs, Validation & Rate Limiting (Q9–Q14)
9. **How do you validate incoming DTOs?**  
   *Simple:* Bean Validation annotations (`@NotNull`, `@NotBlank`, `@Min`, `@Max`, `@Email`) triggered by `@Valid`.  
   *Code:* `OrderDtos.CreateOrderRequest`, `AuthDtos.RegisterRequest`.
10. **How do you validate GPS coordinates beyond null checks?**  
    *Simple:* `GeoUtils.validateCoordinates` rejects `NaN`, `Infinity`, latitudes outside `[-90, 90]`, and longitudes outside `[-180, 180]`.  
    *Code:* `com.tomatolive.common.util.GeoUtils`.
11. **How does `RateLimitFilter` work?**  
    *Simple:* In-memory per-identity token buckets limit bursts on login, orders, location pings, AI support, and webhooks.  
    *Code:* `com.tomatolive.common.ratelimit.RateLimitFilter` returns `429 RATE_LIMIT_EXCEEDED` with `Retry-After: 5`.
12. **Why is the payment webhook rate limit higher (600/min)?**  
    *Simple:* Payment gateways legitimately retry webhooks during traffic spikes; dropping retries delays order acceptance.
13. **How does `CorrelationIdFilter` help debugging?**  
    *Simple:* Reads or generates `X-Correlation-ID`, stores it in SLF4J `MDC`, and returns it in every response header.  
    *Code:* `com.tomatolive.common.filter.CorrelationIdFilter`.
14. **Why is `GET /api/orders` paginated?**  
    *Simple:* Prevents loading thousands of rows into memory at once using Spring Data `Pageable` (`@PageableDefault(size = 20)`).  
    *Code:* `OrderController.listOrders`.

### JWT & Spring Security (Q15–Q21)
15. **What claims are stored inside the JWT?**  
    *Simple:* `sub` (`userId`), `actorId` (customer/restaurant/rider UUID), `email`, `role`, `iat`, and `exp`.  
    *Code:* `JwtService.generateToken`.
16. **Why store both `userId` and `actorId` in the JWT?**  
    *Simple:* Ownership checks compare `caller.getActorId()` directly to `order.getCustomerId()` or `riderId` without an extra DB lookup per request.
17. **How are passwords stored?**  
    *Simple:* Salted adaptive one-way hash via `BCryptPasswordEncoder`.  
    *Code:* `SecurityConfig.passwordEncoder`, `AuthService.register`.
18. **How do you prevent privilege escalation at signup?**  
    *Simple:* `AuthService.register` explicitly forbids `RoleName.ADMIN` with `403 ADMIN_REGISTRATION_FORBIDDEN`.
19. **How is cross-customer data leak prevented?**  
    *Simple:* Every read/track/AI/offer endpoint checks `caller.getRole()` and `caller.getActorId()` against the resource owner (`OrderService.verifyReadAccess`, `SupportToolsService.loadAuthorizedOrder`, `OfferManagementService.verifyRiderOwnership`).
20. **How is CORS configured securely in production?**  
    *Simple:* `SecurityConfig.corsConfigurationSource()` only enables origins explicitly listed in `CORS_ALLOWED_ORIGINS` (filtering out `*`) with `allowCredentials(false)`.
21. **Why is `DispatcherType.ASYNC` permitted in `SecurityConfig`?**  
    *Simple:* `SseEmitter` completes asynchronously on a background thread; Spring Security 6 re-dispatches `ASYNC`, which would fail `AccessDenied` without permitting `DispatcherType.ASYNC`.

### PostgreSQL, PostGIS & Transactions (Q22–Q29)
22. **Why use PostgreSQL `ddl-auto: validate` with Flyway?**  
    *Simple:* Flyway applies versioned SQL migrations (`V1__init_schema.sql`), and Hibernate verifies entities match the exact schema on boot.
23. **Where is PostGIS used?**  
    *Simple:* `CREATE EXTENSION IF NOT EXISTS postgis;` with `GIST` geography indexes on `restaurants` and `riders` coordinates.  
    *Code:* `V1__init_schema.sql`.
24. **Why is PostgreSQL the final authority instead of Redis?**  
    *Simple:* Redis can lose volatile keys on restart or failover; PostgreSQL ACID transactions, `FOR UPDATE` locks, and constraints guarantee invariants can never break.
25. **What does `uq_active_assignment_per_order` enforce?**  
    *Simple:* A partial unique index `ON rider_assignments (order_id) WHERE active = TRUE` lets an order have historical released rows while allowing **at most one** active rider.
26. **What does `FOR UPDATE SKIP LOCKED` do in `OfferTimeoutWorker`?**  
    *Simple:* Multiple workers skip rows already locked by another worker instead of blocking or double-expiring the same offer.  
    *Code:* `@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2")` in `RiderOfferRepository` and `DispatchJobRepository`.
27. **Why did `@Modifying(clearAutomatically = true)` cause a bug during `DELIVERED`?**  
    *Simple:* Clearing the Hibernate `EntityManager` mid-transaction detached `OrderEntity` before `toResponse()` read lazy `items`, throwing `LazyInitializationException`. Changing to `@Modifying(flushAutomatically = true)` fixed it.
28. **How does HikariCP connection pooling help under 300-order concurrency?**  
    *Simple:* Reuses up to 30 pre-warmed PostgreSQL TCP connections (`DB_POOL_MAX=30`) instead of opening a new DB connection per request.
29. **What happens if the database temporarily stalls or rejects a deadlock?**  
    *Simple:* Spring transaction rolls back cleanly; `DispatchStreamWorker` does not `XACK` the message so PEL recovery or DB outbox retries it safely.

### Idempotency & Order State Machine (Q30–Q34)
30. **How does `POST /api/orders` handle concurrent duplicate requests with the same `Idempotency-Key`?**  
    *Simple:* Runs in `PROPAGATION_REQUIRES_NEW`; if two requests race, the loser hits `uq_idempotency_customer_key`, catches `DataIntegrityViolationException`, reads the winner's saved response, and returns it.  
    *Code:* `OrderService.createOrder`.
31. **What if the same key is reused with a different cart or total?**  
    *Simple:* `request_hash` (`SHA-256` of request JSON) mismatches and throws `409 IDEMPOTENCY_CONFLICT`.
32. **How do you enforce payment before restaurant acceptance?**  
    *Simple:* `OrderStateMachine.validateTransition` rejects `ACCEPTED` with `409 PAYMENT_REQUIRED` unless `order.getPaymentStatus() == PaymentStatus.PAID`.
33. **Who can cancel an order and when?**  
    *Simple:* Customer during `PLACED`/`ACCEPTED`, Restaurant during `PLACED`/`ACCEPTED`/`READY`, Admin anytime before terminal `DELIVERED`/`CANCELLED`, Riders never.
34. **What cleanup happens when an order is `CANCELLED` or `DELIVERED`?**  
    *Simple:* Cancels pending dispatch jobs/offers and releases the active `RiderAssignmentEntity` while decrementing `rider.activeOrderCount`.

### Redis, Redis GEO, Streams & Workers (Q35–Q45)
35. **How does Tomato Live store 5-second rider GPS pings at scale?**  
    *Simple:* Every ping updates Redis GEO (`GEOADD`) in memory (`O(log N)`) and only writes to PostgreSQL `rider_locations` every 60s or 250m moved (`persistHistorySelectively`).
36. **How does the 60-second offline rule work?**  
    *Simple:* Each ping updates `lastSeenAt`; `RiderOfflineSweepJob` marks silent riders offline every 10s and removes them from Redis GEO, and `DispatchEngineService` also checks `lastSeenAt >= now - 60s`.
37. **How do you reject stale/out-of-order GPS pings?**  
    *Simple:* `RiderLocationService` compares `pingTimestamp` against `rider.getLastLocationTs()` and returns `409 STALE_LOCATION_UPDATE` if older.
38. **Why use Redis Streams instead of a simple Redis List (`LPUSH`/`RPOP`)?**  
    *Simple:* Streams support Consumer Groups (`dispatch-workers`), consumer acknowledgments (`XACK`), and Pending Entries List (`XPENDING`/`XCLAIM`) recovery on crash.
39. **What caused the initial 300-order dispatch bottleneck (86/300 assigned) and how did you fix it?**  
    *Simple:* Closest riders got flooded with dozens of `PENDING` offers beyond their capacity while 80 other riders stayed idle. Counting `(activeOrderCount + pendingOffers) < capacity` and adding a pending-offer penalty fanned offers across all 100 riders (`300/300` assigned in `29.69s`).
40. **How do you handle duplicate Redis Stream messages?**  
    *Simple:* `DispatchEngineService` checks `order.status == READY`, `assignedRiderId == null`, and `existsByOrderIdAndStatus(PENDING)` under `FOR UPDATE`, plus DB unique index `uq_rider_offers_one_pending_per_order`.
41. **What happens if Redis goes down temporarily when a restaurant clicks `READY`?**  
    *Simple:* `DispatchQueuePublisher` logs a warning instead of failing the HTTP request; `dispatch_jobs` stays `QUEUED` in PostgreSQL and `DispatchStreamWorker` dispatches it automatically once Redis recovers (verified in our Redis pause/unpause test).
42. **What happens if a worker crashes mid-dispatch?**  
    *Simple:* Unacknowledged stream entries are reclaimed via `XCLAIM` after 15s, and `dispatch_jobs` remains `QUEUED` for retry.
43. **How do dead-letter jobs work?**  
    *Simple:* After `maxRetries * 12` exhausted attempts, `DispatchStreamWorker` marks the DB job `DEAD_LETTER` and publishes diagnostic metadata to `tomatolive:dispatch:dlq`.
44. **What happens if a rider rejects or times out on an offer?**  
    *Simple:* `findExcludedRiderIdsForOrder` excludes `REJECTED`/`EXPIRED`/`SUPERSEDED` riders so the next nearest eligible rider receives the next offer.
45. **How do Bonus 1 (Batching) and Bonus 2 (Surge) work without breaking constraints?**  
    *Simple:* A rider carrying 1 order can only receive a 2nd offer if pickup `<= 2 km` and dropoff `<= 3 km` (`isBatchCompatible`), and surge (`demand/riders >= 1.5`) adjusts scoring weights while strictly preserving capacity and radius limits.

### Race Conditions, Webhooks, SSE & AI Support (Q46–Q62)
46. **How do you prevent two riders from accepting the same order simultaneously?**  
    *Simple:* Only one `PENDING` offer exists per order, `acceptOffer` locks `orders` (`FOR UPDATE`), and `uq_active_assignment_per_order` enforces uniqueness in PostgreSQL.
47. **How do you handle the race between `OfferTimeoutWorker` and a rider's last-millisecond `accept`?**  
    *Simple:* Both lock the exact same `rider_offers` row (`FOR UPDATE`). Whoever gets the lock first wins; the other sees `EXPIRED` or `ACCEPTED` and exits cleanly (`409`).
48. **Why use `noRollbackFor = OfferExpiredException.class` on `acceptOffer`?**  
    *Simple:* If a rider clicks accept on an already-past-TTL `PENDING` offer, we throw `409 OFFER_EXPIRED` AND still commit the `EXPIRED` status + re-queue the order in PostgreSQL.
49. **Why verify payment webhooks on the raw `byte[]` body?**  
    *Simple:* JSON re-serialization can alter key order or whitespace, breaking the HMAC-SHA256 signature computed by the payment provider.
50. **Why use `MessageDigest.isEqual` for signature comparison?**  
    *Simple:* Constant-time comparison prevents timing side-channel attacks that guess hex bytes by response latency.
51. **How does replay protection work on `POST /api/payments/webhook`?**  
    *Simple:* Rejects timestamps older than `300s`, stores unique `event_id` + SHA-256 `payload_hash` in `payment_webhook_events`, returns `200 ALREADY_PROCESSED` for exact retries and `409` for tampered replays.
52. **How does SSE (`GET /api/orders/{id}/track`) deliver real-time updates?**  
    *Simple:* `LiveTrackingService` registers an `SseEmitter` per `orderId`, sends initial status/location/ETA, listens to `@TransactionalEventListener(AFTER_COMMIT)` events on location/status changes, and broadcasts to subscribed emitters.
53. **How do you prevent cross-customer SSE leaks?**  
    *Simple:* `subscribe()` validates `order.getCustomerId().equals(caller.getActorId())` and indexes emitters strictly by `orderId`.
54. **How is ETA calculated when no external Maps API is integrated?**  
    *Simple:* `EtaCalculationService` computes Haversine distance (`rider -> restaurant -> customer` before pickup, `rider -> customer` after), divides by `TRACKING_AVG_SPEED_KMH` (`25 km/h`), adds remaining kitchen prep time, and applies a `1.15x` surge multiplier if busy.
55. **How is AI support grounded, and what are the limits of LLM mode?**<br>
    *Simple:* `AiSupportService` runs 6 authorized backend lookups before composing a response. The structured status and ETA fields come from backend state, but optional LLM-generated text is not guaranteed to be factually correct; a deterministic fallback is used when LLM mode is unavailable.
56. **How can a client tell whether the AI answer came from an LLM or the deterministic fallback?**  
    *Simple:* `SupportAskResponse` returns `source` (`llm_tool_grounded` vs `deterministic_grounded`), `llm_used` (`true`/`false`), and `model_used`.
57. **How does `DelayClassificationService` classify delays?**  
    *Simple:* Evaluates deterministic timestamp rules across `orders`, `dispatch_jobs`, and `rider_offers` into `PAYMENT_DELAY`, `RESTAURANT_PREPARATION_DELAY`, `NO_RIDER_AVAILABLE`, `RIDER_ASSIGNMENT_DELAY`, `RIDER_TRAVEL_DELAY`, or `UNKNOWN` with structured JSON evidence.
58. **Why should `EVAL_ACTORS_ENABLED` usually be false outside the evaluator?**<br>
    *Simple:* When enabled, the public `/api/eval/actors` endpoint is unauthenticated and is not covered by the application rate limiter; one request can create up to 1,200 actors and return their JWTs. Enable it only when the evaluator requires it, and disable or restrict it for general public use.

### HR, DevOps & Limitations Questions (Q59–Q62)
59. **Walk through your CI/CD pipeline.**  
    *Simple:* `.github/workflows/ci.yml` runs `mvn -B test`, `mvn -B -DskipTests package`, and `docker build` on JDK 25 for every push/PR to `main`.
60. **What is the biggest performance limitation of the current design?**  
    *Simple:* `LiveTrackingService` stores `SseEmitter` instances in single-JVM memory, so scaling to multiple API instances would require Redis Pub/Sub fan-out for SSE events; also ETA uses straight-line Haversine rather than live road routing.
61. **Have you proven 50,000 orders/day in production?**  
    *Simple (Honest):* No. The testing report contains historical Docker-backed load figures, but this Java 25 audit did not rerun them; the current automated tests use H2 and mocked Redis. A production throughput claim needs a repeatable load test against real PostgreSQL/PostGIS and Redis, followed by cloud soak testing.
62. **What was the toughest bug you fixed while building Tomato Live?**  
    *Simple:* Two real bugs caught by testing: (1) `@Modifying(clearAutomatically = true)` detaching `OrderEntity` before lazy `items` serialized, and (2) nearest-rider offer flooding during the 300-order test that left 80 riders idle until we added pending-offer fan-out counting.
