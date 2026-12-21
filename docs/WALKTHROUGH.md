# Tomato Live — 20-Minute Technical Walkthrough & Interview Guide

---

## Part 1: 20-Minute Presentation Script

### Minute 0–2: Project Overview
- **Problem**: Tomato Live handles the hardest part of food delivery — reliable order lifecycles, 5-second rider GPS tracking, race-free concurrent rider dispatch, live SSE updates, and grounded AI support.
- **Why Modular Monolith**: Instead of premature microservices (network hops, distributed transactions, multi-repo deployment), we built **one Spring Boot 3.3 deployable** with strict package boundaries (`auth`, `order`, `payment`, `rider`, `dispatch`, `tracking`, `support`, `ops`) and **independent background workers** (`DispatchStreamWorker`, `OfferTimeoutWorker`, `RiderOfflineSweepJob`).

### Minute 2–5: API, Security & Idempotency
- **JWT & 4 Roles**: `JwtAuthenticationFilter` validates stateless HS256 JWTs carrying `userId`, `actorId`, and `role` (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`). Every endpoint validates ownership (e.g., Customer A cannot read or track Customer B's order).
- **Order Creation & Idempotency**: `POST /api/orders` requires `Idempotency-Key`. `OrderService` hashes the request (`SHA-256`) and stores an `idempotency_records` row protected by `UNIQUE (customer_id, idempotency_key)`. Concurrent duplicate requests catch `DataIntegrityViolationException` and return the original order; reusing a key with a modified payload returns `409 IDEMPOTENCY_CONFLICT`.
- **State Machine**: `OrderStateMachine` enforces `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`. Restaurants cannot accept before `paymentStatus == PAID`.

### Minute 5–9: Asynchronous Dispatch Engine
- **Why Async**: When a restaurant marks an order `READY`, `OrderService` saves a `dispatch_jobs` outbox row (`QUEUED`) and returns HTTP `200` immediately. After DB commit (`@TransactionalEventListener(AFTER_COMMIT)`), `DispatchQueuePublisher` pushes `{orderId}` to Redis Stream `tomatolive:dispatch:orders`.
- **Selecting a Rider**: `DispatchStreamWorker` reads from consumer group `dispatch-workers`, calls `RiderGeoService.findNearestRiders(...)`, filters out offline/busy/at-capacity/previously-excluded riders, checks batch compatibility (**Bonus 1**) and surge scoring (**Bonus 2**), and creates a 30-second `PENDING` offer.
- **Concurrency Safety**: PostgreSQL is the final authority:
  - `OfferManagementService.acceptOffer` locks `rider_offers`, `orders`, and `riders` rows (`FOR UPDATE`).
  - `RiderRepository.tryReserveCapacity` atomically increments `active_order_count` only when `active_order_count < capacity`.
  - Partial unique index `uq_active_assignment_per_order` prevents any order from ever having two active riders.

### Minute 9–12: Offer Management & Fault Tolerance
- **30-Second Timeout**: `OfferTimeoutWorker` polls every 1s using `FOR UPDATE SKIP LOCKED`, marks expired offers `EXPIRED`, and re-queues the order for the next rider.
- **Timeout vs. Acceptance Race**: Because both `acceptOffer` and `OfferTimeoutWorker` lock the same `rider_offers` row (`FOR UPDATE`), they serialize cleanly. Late acceptance throws `409 OFFER_EXPIRED`.
- **Worker Crash Recovery**: Redis Streams keeps unacknowledged messages in the Pending Entries List (PEL); `DispatchStreamWorker.recoverAndRetryJobs` reclaims idle PEL entries after 15s and retries DB outbox `QUEUED`/`EXHAUSTED` jobs.

### Minute 12–15: Rider Location, Redis GEO & SSE Live Tracking
- **5-Second Pings**: `POST /api/riders/{id}/location` validates lat/lng and rejects out-of-order timestamps, updates Redis GEO (`O(log N)`), and only writes `rider_locations` history every 60s or 250m moved.
- **60-Second Offline Rule**: `RiderOfflineSweepJob` removes riders silent for >60s from Redis GEO and sets `online = false`.
- **SSE & ETA**: `GET /api/orders/{id}/track` opens an `SseEmitter`, verifies ownership, sends initial `order_status` + `rider_location` + `eta_update`, and streams live updates whenever the rider moves or status changes.

### Minute 15–17: Payment Webhook & AI Customer Support
- **Webhook**: `POST /api/payments/webhook` reads exact raw `byte[]` body, verifies `HMAC-SHA256(secret, "<t>.<body>")` with constant-time compare, enforces 300s timestamp window, validates amount, and prevents replay using unique `event_id`.
- **AI Support**: `POST /api/support/ask` calls 6 authorized tools (`SupportToolsService`) and `DelayClassificationService` to diagnose real causes (`NO_RIDER_AVAILABLE`, `RESTAURANT_PREPARATION_DELAY`, etc.) with evidence and deterministic fallback if no LLM key is set.

### Minute 17–20: Testing, Simulator & Deployment
- Show `DispatchRaceIntegrationTest` (including 100 riders + 300 concurrent orders with 0 double assignments & 0 capacity violations).
- Explain `scripts/simulate-load.py` / `scripts/LoadSimulator.java`, `Dockerfile`, `docker-compose.yml`, and `/docs` Swagger UI.

---

## Part 2: 30 Technical Interview Questions & Answers

### 1. How do you prevent two riders from receiving/accepting the same order?
- **Simple**: Only one rider receives an offer at a time, and when accepting, the database locks the order and has a unique rule allowing only one active assignment per order.
- **Technical**: `DispatchEngineService` enforces one `PENDING` offer per order (`uq_rider_offers_one_pending_per_order`). In `OfferManagementService.acceptOffer`, PostgreSQL row locks (`SELECT ... FOR UPDATE`) on `rider_offers` and `orders` serialize competing threads, and `uq_active_assignment_per_order` (`UNIQUE (order_id) WHERE active = TRUE`) rejects any second active assignment at the database level.
- **File**: `com.tomatolive.dispatch.service.OfferManagementService` (`acceptOffer`), `V1__init_schema.sql`.
```java
OrderEntity order = orderRepository.findByIdForUpdate(offer.getOrderId()).orElseThrow(...);
if (order.getAssignedRiderId() != null || riderAssignmentRepository.findByOrderIdAndActiveTrue(order.getId()).isPresent()) {
    throw new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_ASSIGNED", ...);
}
```

### 2. What happens if a rider accepts after 30 seconds?
- **Simple**: The system rejects the late click with a conflict error and automatically offers the order to the next nearby rider.
- **Technical**: `acceptOffer` locks the `rider_offers` row (`FOR UPDATE`) and checks `offer.getExpiresAt().isAfter(now)`. If expired, it updates the offer to `EXPIRED` (using `noRollbackFor = OfferExpiredException.class` so the status change persists), re-enqueues the order, and throws `409 OFFER_EXPIRED`.
- **File**: `com.tomatolive.dispatch.service.OfferManagementService`, `OfferTimeoutWorker`.
```java
if (offer.getStatus() == OfferStatus.EXPIRED || (offer.getStatus() == OfferStatus.PENDING && !offer.getExpiresAt().isAfter(now))) {
    offer.setStatus(OfferStatus.EXPIRED);
    ...
    throw new OfferExpiredException("Offer has expired and can no longer be accepted.");
}
```

### 3. How do you prevent two orders from exceeding rider capacity?
- **Simple**: We reserve capacity with a conditional database update (`active_order_count < capacity`) plus a database check constraint so it can never go over the limit.
- **Technical**: `RiderRepository.tryReserveCapacity` runs an atomic SQL `UPDATE riders SET active_order_count = active_order_count + 1 WHERE id = :riderId AND active_order_count < capacity`. If `0` rows are affected, `acceptOffer` aborts with `409 RIDER_CAPACITY_EXCEEDED`. PostgreSQL also enforces `CHECK (active_order_count >= 0 AND active_order_count <= capacity)`.
- **File**: `com.tomatolive.rider.repository.RiderRepository`.
```java
int reserved = riderRepository.tryReserveCapacity(riderId, now);
if (reserved == 0) {
    throw new ApiException(HttpStatus.CONFLICT, "RIDER_CAPACITY_EXCEEDED", ...);
}
```

### 4. Why is dispatch asynchronous?
- **Simple**: Marking food `READY` shouldn't wait for rider search or retries; the restaurant gets an instant response while a background worker finds the rider.
- **Technical**: `OrderService.updateOrderStatus` commits `READY` + a `dispatch_jobs` outbox record and returns `200 OK` immediately. `@TransactionalEventListener(phase = AFTER_COMMIT)` in `DispatchQueuePublisher` pushes the job to Redis Streams without blocking Tomcat HTTP threads.
- **File**: `com.tomatolive.dispatch.service.DispatchQueuePublisher`.

### 5. Why use Redis GEO?
- **Simple**: Redis keeps every rider's latest GPS point in memory so finding the nearest riders takes milliseconds instead of scanning database tables.
- **Technical**: `GEOADD` and `GEORADIUS` operate on sorted-set geohashes in `O(log N + M)` time inside Redis RAM, easily sustaining 5-second location pings from thousands of riders.
- **File**: `com.tomatolive.rider.service.RiderGeoService`.

### 6. Why use PostgreSQL transactions as the final authority?
- **Simple**: Cache/Redis state can lag or expire, whereas PostgreSQL transactions and unique constraints guarantee we never double-assign an order or overbook a rider.
- **Technical**: Redis locks are susceptible to GC pauses and split-brain; PostgreSQL ACID transactions with `FOR UPDATE` row locks, `CHECK` constraints, and partial unique indexes provide strict serializability for assignments and capacity.
- **File**: `V1__init_schema.sql`, `OfferManagementService`.

### 7. How do you handle duplicate queue events?
- **Simple**: Before sending an offer, the worker checks if the order already has a pending offer or an assigned rider, and safely skips duplicates.
- **Technical**: `DispatchEngineService.processOrderDispatch` locks the order and checks `order.getStatus() == READY`, `order.getAssignedRiderId() == null`, and `riderOfferRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)` before creating any offer, plus partial unique index `uq_rider_offers_one_pending_per_order`.
- **File**: `com.tomatolive.dispatch.service.DispatchEngineService`.

### 8. What happens if a worker crashes?
- **Simple**: Another worker reclaims unfinished messages from Redis after 15 seconds, and our database outbox table ensures no ready order is ever forgotten.
- **Technical**: `DispatchStreamWorker.recoverAndRetryJobs` calls Redis `XPENDING`/`XCLAIM` for messages idle >= 15s and polls `dispatch_jobs` (`QUEUED`/`EXHAUSTED`) using `FOR UPDATE SKIP LOCKED`.
- **File**: `com.tomatolive.dispatch.service.DispatchStreamWorker`.

### 9. How do you detect offline riders?
- **Simple**: Every GPS ping refreshes a timestamp; if 60 seconds pass without a ping, a scheduled sweep marks the rider offline and removes them from dispatch search.
- **Technical**: `RiderLocationService` sets `lastSeenAt` and a Redis TTL key. `RiderOfflineSweepJob` runs every 10s to mark stale riders `online = false` and `ZREM` them from `tomatolive:riders:geo`. `DispatchEngineService` also filters by `lastSeenAt >= now - 60s` in real time.
- **File**: `com.tomatolive.rider.service.RiderOfflineSweepJob`.

### 10. How do you calculate ETA?
- **Simple**: We compute straight-line distance from rider to restaurant to customer (or rider to customer after pickup), divide by average speed, and add remaining prep time and a small surge buffer if busy.
- **Technical**: `EtaCalculationService` uses Haversine distance (`GeoUtils.haversineKm`), configurable `TRACKING_AVG_SPEED_KMH` (`25 km/h`), remaining kitchen prep time before `READY`, and a `1.15x` multiplier when active demand ratio exceeds `SURGE_DEMAND_RATIO_THRESHOLD`.
- **File**: `com.tomatolive.tracking.service.EtaCalculationService`.

### 11. How do you prevent webhook replay attacks?
- **Simple**: Every webhook has a signed timestamp (must be within 5 minutes) and a unique event ID stored in the database so it cannot be replayed or altered.
- **Technical**: `PaymentWebhookService` checks `|now - t| <= 300s`, verifies `HMAC-SHA256(secret, t + "." + rawBody)` with constant-time comparison, and stores `event_id` with a `UNIQUE` constraint and SHA-256 payload hash in `payment_webhook_events`.
- **File**: `com.tomatolive.payment.service.PaymentWebhookService`.

### 12. How does the AI know the actual order status?
- **Simple**: It never guesses—every question first runs real backend functions that query the database and Redis for that customer's order.
- **Technical**: `AiSupportService` invokes 6 authorized methods on `SupportToolsService` (`getOrderDetails`, `getOrderStatus`, `getRiderLocation`, `getOrderETA`, `getOrderTimeline`, `classifyDelayReason`) and falls back to a deterministic template if `AI_API_KEY` is absent or fails.
- **File**: `com.tomatolive.support.service.AiSupportService`, `SupportToolsService`.

### 13. How would you scale location writes?
- **Simple**: We keep 5-second pings in Redis RAM and only write to PostgreSQL history once a minute or when the rider moves 250 meters.
- **Technical**: `RiderLocationService.persistHistorySelectively` throttles `rider_locations` inserts, eliminating write amplification while Redis GEO absorbs high-frequency updates.
- **File**: `com.tomatolive.rider.service.RiderLocationService`.

### 14. How would you handle 100 riders and 300 orders concurrently?
- **Simple**: Redis Streams distributes the 300 orders across worker threads, Redis GEO ranks riders quickly, and PostgreSQL row locks ensure zero double assignments or capacity breaches.
- **Technical**: Verified in `DispatchRaceIntegrationTest#hundredRidersAndThreeHundredOrdersConcurrentDispatchHasZeroDoubleAssignmentsOrCapacityViolations`: 300 orders dispatched and accepted across 20 concurrent threads yielded `0` duplicate assignments and `0` capacity violations.
- **File**: `src/test/java/com/tomatolive/DispatchRaceIntegrationTest.java`.

### 15. Why read the raw `byte[]` body in the payment webhook controller?
- **Simple**: Even adding a single space when re-formatting JSON changes the HMAC signature, so we verify against the exact bytes received.
- **Technical**: `@RequestBody byte[] rawBody` preserves exact byte ordering and whitespace before Jackson deserialization.
- **File**: `com.tomatolive.payment.controller.PaymentWebhookController`.

### 16. Why use constant-time comparison for webhook signatures?
- **Simple**: Normal string comparison stops at the first wrong character, which leaks timing clues to attackers; constant-time comparison always checks all bytes.
- **Technical**: `HashUtils.constantTimeEquals` wraps `MessageDigest.isEqual(...)` to prevent timing side-channel attacks.
- **File**: `com.tomatolive.common.util.HashUtils`.

### 17. Why use `@TransactionalEventListener(phase = AFTER_COMMIT)` for publishing to Redis Streams?
- **Simple**: If we pushed to Redis before PostgreSQL finished committing, the worker might wake up and not see the `READY` order yet.
- **Technical**: `AFTER_COMMIT` guarantees the `OrderEntity` (`READY`) and `DispatchJobEntity` (`QUEUED`) are durable and visible to worker connections before the stream message is emitted.
- **File**: `com.tomatolive.dispatch.service.DispatchQueuePublisher`.

### 18. How does `Idempotency-Key` work under concurrent duplicate requests?
- **Simple**: The database has a unique constraint per customer + key, so if two identical requests race, the second one catches the duplicate error and returns the first request's saved response.
- **Technical**: `OrderService.createOrder` executes in `PROPAGATION_REQUIRES_NEW`, catches `DataIntegrityViolationException` on `uq_idempotency_customer_key`, verifies the SHA-256 `requestHash`, and replays the stored `OrderResponse` (or returns `409` on payload mismatch).
- **File**: `com.tomatolive.order.service.OrderService`.

### 19. How do you prevent one customer from seeing another customer's SSE tracking stream?
- **Simple**: Before opening the SSE stream, we check the customer ID inside their JWT token against the order's customer ID.
- **Technical**: `LiveTrackingService.subscribe` enforces `caller.getRole() == ADMIN || order.getCustomerId().equals(caller.getActorId())`, throwing `403 FORBIDDEN` otherwise, and stores emitters in a `ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseEmitter>>` keyed strictly by `orderId`.
- **File**: `com.tomatolive.tracking.service.LiveTrackingService`.

### 20. Why did Spring Security need `DispatcherType.ASYNC` permitted for SSE?
- **Simple**: SSE finishes on a background thread, and without allowing async dispatches Spring Security blocks the final response close.
- **Technical**: Spring Security 6's `AuthorizationFilter` evaluates `DispatcherType.ASYNC` by default; permitting `DispatcherType.ASYNC` and `DispatcherType.ERROR` in `SecurityConfig` allows `SseEmitter.complete()` to flush cleanly after the initial request was already authenticated.
- **File**: `com.tomatolive.auth.security.SecurityConfig`.

### 21. Why did `@Modifying(clearAutomatically = true)` cause a bug in `OrderService` and how did you fix it?
- **Simple**: Clearing Hibernate's session mid-transaction detached the order before its items were read; removing `clearAutomatically` kept it attached.
- **Technical**: `RiderRepository.releaseCapacity` previously cleared the `EntityManager`, detaching `OrderEntity` before `toResponse()` accessed lazy `items`. Switching to `@Modifying(flushAutomatically = true)` preserves session continuity.
- **File**: `com.tomatolive.rider.repository.RiderRepository`.

### 22. How does `FOR UPDATE SKIP LOCKED` help workers scale?
- **Simple**: If multiple workers check expired offers at the same time, each worker skips rows already locked by another worker instead of waiting.
- **Technical**: `RiderOfferRepository.findExpiredPendingOffersForUpdate` uses `@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2")`, which Hibernate 6 translates to PostgreSQL `FOR UPDATE SKIP LOCKED`.
- **File**: `com.tomatolive.dispatch.repository.RiderOfferRepository`.

### 23. How does your delay classifier avoid guessing?
- **Simple**: It inspects actual timestamps—payment time, prep time, rejected offers, and travel duration—and returns the exact evidence alongside the category.
- **Technical**: `DelayClassificationService` evaluates deterministic thresholds across `orders`, `dispatch_jobs`, and `rider_offers`, persists `evidence_json` in `delay_classifications`, and returns the structured evidence map.
- **File**: `com.tomatolive.support.service.DelayClassificationService`.

### 24. How does Bonus 1 (Batch Dispatch) keep delivery quality safe?
- **Simple**: A rider carrying one order can only get a second order if both pickups and dropoffs are geographically close.
- **Technical**: `DispatchEngineService.isBatchCompatible` checks Haversine distance between existing active assignments' restaurant/delivery coordinates and the new order against `batchCompatibleMaxDistanceKm`.
- **File**: `com.tomatolive.dispatch.service.DispatchEngineService`.

### 25. How does Bonus 2 (Surge-Aware Assignment) work?
- **Simple**: When open orders exceed available riders by 1.5x, our scoring slightly boosts batch-eligible riders while still respecting distance and capacity.
- **Technical**: `DispatchEngineService.computeAssignmentScore` computes `demandRatio = activeDemand / availableRiders` and adjusts the load penalty dynamically without relaxing radius or capacity constraints.
- **File**: `com.tomatolive.dispatch.service.DispatchEngineService`.

### 26. How does Bonus 3 (Rate Limiting) protect endpoints without breaking payment retries?
- **Simple**: Each endpoint has its own token bucket limits, with a generous limit for webhooks so real payment retries aren't blocked.
- **Technical**: `RateLimitFilter` enforces per-identity token buckets on login, order creation, location pings, AI support (30/min), and payment webhooks (600/min).
- **File**: `com.tomatolive.common.ratelimit.RateLimitFilter`.

### 27. How do you avoid N+1 or excessive memory issues when listing orders?
- **Simple**: Order listings use Spring Data `Pageable` pagination so large datasets are returned in bounded pages.
- **Technical**: `OrderController.listOrders` accepts `Pageable` (`@PageableDefault(size = 20)`) and delegates to paginated `OrderRepository` queries.
- **File**: `com.tomatolive.order.controller.OrderController`.

### 28. Why use `X-Correlation-ID`?
- **Simple**: It attaches a unique ID to every request's logs so you can trace one order action across filters, controllers, and services.
- **Technical**: `CorrelationIdFilter` populates SLF4J `MDC` with `correlationId` and echoes `X-Correlation-ID` in HTTP responses.
- **File**: `com.tomatolive.common.filter.CorrelationIdFilter`.

### 29. Why is `EVAL_ACTORS_ENABLED` false by default?
- **Simple**: Creating 100 fake riders with valid tokens is great for testing, so it must stay turned off in real production unless explicitly enabled.
- **Technical**: `EvalActorsService` checks `tomatolive.eval.actors-enabled` (`false` in `application.yml` and `application-production.yml`), throwing `403 EVAL_DISABLED` if disabled.
- **File**: `com.tomatolive.eval.EvalActorsService`.

### 30. How does graceful shutdown protect in-flight requests and workers?
- **Simple**: When the server stops, it waits up to 30 seconds for active HTTP requests and database work to finish cleanly instead of killing them mid-flight.
- **Technical**: `server.shutdown: graceful` and `spring.lifecycle.timeout-per-shutdown-phase: 30s` drain active Tomcat requests and scheduled tasks cleanly on `SIGTERM`.
- **File**: `src/main/resources/application.yml`.
