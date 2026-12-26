# Tomato Live - 20-Minute Technical Walkthrough

This walkthrough is grounded in the inspected source, verified Maven/Testcontainers suites, and isolated Docker production-profile benchmarks (`26 December 2026`). Public backend deployment via the [render.yaml](../render.yaml) Free Demo (`singapore`) is still **pending account-owner approval**, so do not claim a public backend URL is live until deployed and verified. Adjust the script to describe your own contribution honestly: say "the project implements" for code you did not personally write.

## 0:00-1:00 - Introduction and problem

### Simple explanation

A food-delivery backend has to keep orders correct while restaurants, customers, and riders make requests at the same time. It also needs to find nearby riders, track locations, and explain delays without exposing another customer's data.

### Technical explanation

Tomato Live is a food-delivery backend project. The main challenge is coordinating orders and moving riders safely; this walkthrough will show the code design and the limits of what has been run.

### Source files

- [pom.xml](../pom.xml): Java 25, Spring Boot 3.5.16, dependencies.
- [application.yml](../src/main/resources/application.yml): runtime defaults.
- [ARCHITECTURE.md](../ARCHITECTURE.md): module and request-flow description.

### Speaking script

> "Tomato Live is a backend for reliable food-order dispatch and tracking. The problem is not only saving an order: multiple requests can arrive at once, riders move, and customers need accurate updates. The design keeps durable business state in PostgreSQL and uses Redis for fast location search and queued work. The project is organized as one Spring Boot service with modules, rather than many services that would need distributed transactions."

### Demo

Show the architecture diagram and `https://tomato-live-black.vercel.app` (noting the backend API URL is pending Render approval, so run demos against the verified local Docker stack).

### Likely question

**Why a modular monolith?**
It keeps deployment and transactions simpler for a student-scale project while preserving package boundaries. A later split should be based on measured scaling or ownership needs, not assumed in advance.

## 1:00-4:00 - Architecture and technology stack

### Simple explanation

The API checks who is calling, sends work to the matching service, saves important changes in the database, and uses Redis for information that needs to be found quickly.

### Technical explanation

The flow is HTTP controller -> service -> repository. Spring Security authenticates JWTs, and service methods check roles and resource ownership. Flyway owns schema creation; Hibernate validates mappings. When an order becomes ready, a database dispatch job is committed before an after-commit event publishes to Redis Streams.

### Source files

- [SecurityConfig.java](../src/main/java/com/tomatolive/auth/security/SecurityConfig.java)
- [OrderController.java](../src/main/java/com/tomatolive/order/controller/OrderController.java)
- [OrderService.java](../src/main/java/com/tomatolive/order/service/OrderService.java)
- [V1__init_schema.sql](../src/main/resources/db/migration/V1__init_schema.sql)
- [DispatchQueuePublisher.java](../src/main/java/com/tomatolive/dispatch/service/DispatchQueuePublisher.java)

### Speaking script

> "A request enters through a controller, but the controller does not make the business decision by itself. The service checks ownership and business rules, and repositories persist the result. PostgreSQL is authoritative for order state. Redis is an accelerator and queue, not the only copy of a ready order. The transaction commits first, and then the dispatch event is published."

### Demo

Open local `http://localhost:8080/docs` and `http://localhost:8080/v3/api-docs` on the running Docker stack (public Render `/docs` is pending deployment approval).

### Likely question

**What if Redis is down just after the order is ready?**
The order and dispatch job are committed to PostgreSQL first (`dispatch_jobs` row with status `QUEUED`). Even if Redis is temporarily down or misses an event, `DispatchStreamWorker.recoverAndRetryJobs` polls due `QUEUED`/`EXHAUSTED` jobs in short per-order transactions, while `reclaimPendingRedisMessages` claims un-ACKed PEL messages older than 15 seconds. Both Redis Streams consumer groups (`DispatchStreamRedisIT`) and DB recovery paths are verified.

## 4:00-7:00 - Authentication and order creation

### Simple explanation

JWT authentication identifies the caller and its role. Order creation then checks the caller is a customer and uses an idempotency key so a retry does not create a duplicate order.

### Technical explanation and method walkthrough

Authentication and order creation flow:

1. `AuthService` verifies credentials and uses BCrypt for passwords.
2. `JwtService` creates a signed token containing the actor and role claims.
3. `JwtAuthenticationFilter` validates the token on each protected request; `SecurityConfig` enforces authentication and roles.
4. `OrderService.createOrder` checks the customer role and validates the restaurant and order details.
5. It requires `Idempotency-Key`, hashes the request, and either returns the stored result for an identical retry or rejects a changed payload with `409`.
6. A database uniqueness constraint protects the idempotency record if two requests race.

### Source files

- [AuthService.java](../src/main/java/com/tomatolive/auth/service/AuthService.java) - registration and login.
- [JwtService.java](../src/main/java/com/tomatolive/auth/security/JwtService.java) - JWT creation and validation.
- [JwtAuthenticationFilter.java](../src/main/java/com/tomatolive/auth/security/JwtAuthenticationFilter.java) - request authentication.
- [SecurityConfig.java](../src/main/java/com/tomatolive/auth/security/SecurityConfig.java) - route and role policy.
- [OrderService.java](../src/main/java/com/tomatolive/order/service/OrderService.java) - `createOrder` and idempotency handling.
- [OrderStateMachineAndIdempotencyTest.java](../src/test/java/com/tomatolive/OrderStateMachineAndIdempotencyTest.java)

### Speaking script

> "A password is checked with BCrypt at login, and the server returns a signed JWT. Spring Security validates that token on protected API calls, while the service still checks that the caller owns the resource. When creating an order, the client sends an idempotency key. Retrying the same request returns the saved order instead of creating another one."

### Demo

Show the auth routes and order creation code or run a local test flow. Repeat the same order payload and key, then change the payload while keeping the key; expect a replay and then `409 IDEMPOTENCY_CONFLICT`.

### Likely question

**Why keep both JWT role checks and resource-ownership checks?**
A valid token proves identity and role, but does not prove that the caller owns a particular order.

## 7:00-9:00 - Payment verification and order state machine

### Simple explanation

The webhook signature checks who sent the payment update and whether its body was changed. The order state machine prevents skipping required steps, such as accepting an unpaid order.

### Technical explanation

`PaymentWebhookController` passes the raw request bytes to `PaymentWebhookService`. The service checks timestamp freshness, verifies HMAC-SHA256 over the timestamp and exact bytes, and deduplicates event IDs. `OrderStateMachine` validates legal status changes and role ownership; restaurant acceptance is gated on payment status.

### Source files

- [PaymentWebhookController.java](../src/main/java/com/tomatolive/payment/controller/PaymentWebhookController.java)
- [PaymentWebhookService.java](../src/main/java/com/tomatolive/payment/service/PaymentWebhookService.java)
- [OrderStateMachine.java](../src/main/java/com/tomatolive/order/service/OrderStateMachine.java)
- [PaymentWebhookSecurityTest.java](../src/test/java/com/tomatolive/PaymentWebhookSecurityTest.java)
- [OrderStateMachineAndIdempotencyTest.java](../src/test/java/com/tomatolive/OrderStateMachineAndIdempotencyTest.java)

### Speaking script

> "The webhook is not trusted just because it is valid JSON. The service checks a fresh timestamp and the HMAC over the exact raw body bytes. It rejects invalid signatures and duplicate or replayed events. The state machine also makes sure that the restaurant cannot accept an order before payment is marked successful. The configured test webhook secret is only for local tests, never real payment traffic."

### Demo

In tests, show an invalid signature, an expired timestamp, a valid local test event, and duplicate delivery. Never display or use a test secret for real payment processing.

### Likely question

**What does signing the raw body protect against?**

If even whitespace or another byte changes after signing, the signature no longer matches; parsing and re-serializing JSON before checking could hide such changes.

## 9:00-13:00 - Asynchronous dispatch and rider assignment

### Simple explanation

When food is ready, the API does not wait while it searches for a rider. A worker checks nearby riders and sends one a short-lived offer. The database prevents two riders from taking the same order or a rider from exceeding capacity.

### Technical explanation and method walkthrough

- `DispatchQueuePublisher` publishes after the order transaction commits.
- `DispatchStreamWorker` consumes messages from a Redis Stream consumer group and recovers pending messages/jobs.
- `DispatchEngineService.processOrderDispatch` locks the order, checks current state and existing offers, searches nearby riders, and creates a pending offer.
- `OfferTimeoutWorker` periodically expires timed-out offers and re-queues eligible orders.
- `OfferManagementService.acceptOffer` checks the caller and offer, locks rows, atomically reserves rider capacity, then creates the assignment.
- PostgreSQL constraints backstop application checks, including one active assignment per order and capacity bounds.

### Source files

- [DispatchQueuePublisher.java](../src/main/java/com/tomatolive/dispatch/service/DispatchQueuePublisher.java)
- [DispatchStreamWorker.java](../src/main/java/com/tomatolive/dispatch/service/DispatchStreamWorker.java)
- [DispatchEngineService.java](../src/main/java/com/tomatolive/dispatch/service/DispatchEngineService.java)
- [OfferManagementService.java](../src/main/java/com/tomatolive/dispatch/service/OfferManagementService.java)
- [OfferTimeoutWorker.java](../src/main/java/com/tomatolive/dispatch/service/OfferTimeoutWorker.java)
- [RiderRepository.java](../src/main/java/com/tomatolive/rider/repository/RiderRepository.java)
- [DispatchRaceIntegrationTest.java](../src/test/java/com/tomatolive/DispatchRaceIntegrationTest.java)

### Speaking script

> "Redis GEO gives the worker a fast shortlist of nearby riders, and a Redis Stream distributes ready-order work. Offers expire so one unavailable rider does not block the order forever. But Redis is not trusted to guarantee assignment correctness. The accept path locks the offer, order, and rider records and reserves capacity through a conditional database update. A partial unique index prevents a second active assignment. That is the core defense against a race condition."

### Demo

Show `DispatchStreamWorker` (3-thread batch worker with shared non-blocking `XREADGROUP`, 20ms poll), `DispatchEngineService` (chunked candidate queries, 250ms macro surge snapshot, `TransactionSynchronizationManager` in-flight slot guard), and `DispatchRaceIntegrationTest`. Explain that both in-memory race tests AND isolated Docker 200-order/100-rider PostgreSQL + Redis benchmarks passed (`200/200` assigned, `0` duplicate active assignments, `0` capacity violations).

### Likely questions

**Why use Redis GEO instead of scanning PostgreSQL?**
It is a fast index for frequently changing current positions. The durable rider/order records remain in PostgreSQL.

**What does `FOR UPDATE` mean?**
The database temporarily locks a selected row so competing transactions wait before changing the same business state.

## 13:00-15:00 - Redis location tracking and SSE

### Simple explanation

Rider phones send coordinates. Redis keeps the latest position, and customers can receive status, location, and ETA updates through a long-lived HTTP connection.

### Technical explanation

`RiderLocationService` validates coordinates and timestamps, updates Redis GEO (`GEOADD` + 90s TTL pipelined in one round-trip) outside PostgreSQL transactions on every ping, throttles redundant PostgreSQL `riders` updates to 3 seconds / 100 meters (always syncing explicit timestamps immediately), and selectively persists `rider_locations` history (60s / 250m). `RiderOfflineSweepJob` marks silent riders (`> 60s`) offline and evicts Redis GEO + sync cache entries. `LiveTrackingService.subscribe` checks order ownership, creates a 30-minute `SseEmitter`, and pushes live `order_status`, `rider_location`, and `eta_update` events; `frontend/src/lib/sse.ts` consumes this stream cross-origin via `fetch` `ReadableStream` with `Authorization: Bearer` headers.

### Source files

- [RiderLocationService.java](../src/main/java/com/tomatolive/rider/service/RiderLocationService.java)
- [RiderGeoService.java](../src/main/java/com/tomatolive/rider/service/RiderGeoService.java)
- [RiderOfflineSweepJob.java](../src/main/java/com/tomatolive/rider/service/RiderOfflineSweepJob.java)
- [LiveTrackingService.java](../src/main/java/com/tomatolive/tracking/service/LiveTrackingService.java)
- [EtaCalculationService.java](../src/main/java/com/tomatolive/tracking/service/EtaCalculationService.java)

### Speaking script

> "The rider sends location updates, but saving every frequent ping to PostgreSQL would create unnecessary write load. Redis GEO keeps the latest point for nearby searches, while the database stores selected history. SSE lets the server push updates to the customer. ETA is an estimate based on straight-line distance and configured speed, not a live road-routing service."

### Demo

For browser EventSource, authenticate with `POST /api/orders/{id}/track-session` and show the short-lived HttpOnly cookie, then open the order's tracking URL. A same-origin setup is expected; never put the JWT in a URL. Show actual events only if received.

### Likely question

**What is a limitation of the current SSE design?**
Subscribers are in one JVM's memory and there is no periodic heartbeat. Multiple API instances would need event fan-out and proxy behavior tests.

## 15:00-17:00 - AI support and customer privacy

### Simple explanation

The support feature first asks the backend for the user's real order details. If no AI key is configured, a rule-based answer still works. If an LLM is used, it receives the grounded data to help phrase the response.

### Technical explanation

`AiSupportService` calls authorized backend tools, but the optional provider receives only a minimized allowlist of status, payment/dispatch state, ETA method/minutes, and delay category. It does not receive addresses, exact coordinates, order IDs, timeline messages, or raw tool results. Common credentials and personal information in the question are redacted; exact-location questions use the deterministic local answer. The provider path was not tested with an actual key in this validation.

### Source files

- [AiSupportService.java](../src/main/java/com/tomatolive/support/service/AiSupportService.java)
- [SupportToolsService.java](../src/main/java/com/tomatolive/support/service/SupportToolsService.java)
- [DelayClassificationService.java](../src/main/java/com/tomatolive/support/service/DelayClassificationService.java)
- [TrackingAndSupportIntegrationTest.java](../src/test/java/com/tomatolive/TrackingAndSupportIntegrationTest.java)

### Speaking script

> "The support service checks the caller's order access and gets the real facts from backend tools. If an external model is configured, it sees only a minimal set of non-location facts; exact-location questions stay local. The API's structured status and ETA fields remain grounded in backend data. I have not verified a real external provider call, so I do not claim that integration is live."

### Demo

Ask about a local test order. Point out the `source`, `llm_used`, status, and ETA fields. Use another customer's order ID only in a negative authorization test and do not display private data.

### Likely question

**How do you reduce hallucinations?**
Use authorized backend tools for facts, keep structured values authoritative, and provide deterministic fallback behavior when the model is absent.

## 17:00-19:00 - Testing, evidence, and performance results

### Simple explanation

We verified **38 unit/MVC tests**, **4 real PostgreSQL/PostGIS & Redis Testcontainers integration tests**, **5 frontend Vitest + Vite build checks**, **8 production-profile Docker contract checks** (HMAC, SSE, offer expiry, offline sweep, AI support) + Actuator probe checks, and a full **200-order / 100-moving-rider concurrent benchmark** with zero duplicates and zero errors.

### Technical explanation

- **Surefire (`mvn -B clean test package`)**: **38/38 passed** (0 failures, 0 errors, 0 skipped), including 3 `DispatchEngineServicePruningTest` regression tests, `CloudServiceUrlsTest` `spring.factories` verification, and `RiderOfflineSweepJobTest`.
- **Testcontainers Failsafe (`mvn -B -Pintegration-test verify`)**: **4/4 passed** against real disposable `postgis/postgis:16-3.4-alpine` and `redis:7.4-alpine` (`CancelVsAcceptPostgresIT`, `PostgresPostgisIT`, `RiderGeoRedisIT`, `DispatchStreamRedisIT`).
- **200-Order / 100-Rider Primary Benchmark (`2.0 vCPU / 1 GiB`, `DB_POOL_MAX=15`, `G1GC`)**: **`200/200` assigned & delivered**, `0` pending, `0` failed, `0` conflicts, **`0` duplicate assignments**, **`0` capacity violations**, `0` Hikari timeouts, `0` errors, Redis `lag=0`/`pending=0`; Avg **`27.99 s`**, P95 **`36.55 s`**, RSS `521–575.6 MiB`. (With `SerialGC` at `DB_POOL_MAX=12`: `200/200` assigned, Avg `29.33 s`, lower RSS `447.4–479.4 MiB`.)

### Source and evidence files

- [TESTING_REPORT.md](TESTING_REPORT.md)
- [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md)
- [Dockerfile](../Dockerfile)
- [docker-compose.yml](../docker-compose.yml)
- [DispatchRaceIntegrationTest.java](../src/test/java/com/tomatolive/DispatchRaceIntegrationTest.java)

### Speaking script

> "Beyond 38 unit and MVC tests and 4 Testcontainers PostGIS/Redis integration tests, we benchmarked the containerized production image under 200 concurrent orders and 100 moving riders. By caching `JwtParser`, removing per-poll blocking Redis sockets, offloading Redis GEO out of Postgres transactions, and introducing 3-thread batch dispatch with an in-flight rider slot guard, the `2.0 vCPU` `G1GC` container completed 200/200 deliveries with zero errors, zero Hikari timeouts, and zero duplicate assignments. Public Render deployment is pending approval."

### Likely question

**What remaining cloud verification is needed?**
Approve Git push + the Render Free Demo Blueprint ([render.yaml](../render.yaml), `singapore`: single unified Free Web with `DISPATCH_WORKER_ENABLED=true`, Free Postgres 16 + PostGIS, and Free Valkey 8 Key Value with `persistenceMode: off`), noting the 15-min Web spin-down, 30-day Postgres expiration, and volatile cache caveats (with paid continuous options documented in [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md)), then wire `VITE_API_BASE_URL` on Vercel (`https://tomato-live-black.vercel.app`).

## 19:00-20:00 - Conclusion

### Speaking script

> "Tomato Live combines Spring Security, transactional PostgreSQL/PostGIS state, Redis GEO and Streams, live SSE tracking, and tool-grounded support with verified `200/200` concurrent dispatch safety. Our frontend is live on Vercel, and once our Render Free Demo Web Service, Free Postgres + PostGIS, and Free Valkey 8 Key Value Blueprint is approved and wired, the full public stack is ready for demonstration."

### What to show

Close with the architecture diagram, the `200/200` `G1GC` benchmark table, and `https://tomato-live-black.vercel.app`. State clearly that the GitHub repo is public (`https://github.com/sunilganganagunta/tomato-live-backend`), latest local optimizations await final commit/push approval, and public backend deployment is pending.

### Likely question

**Which part should be improved next?**

Verify Flyway migrations, Valkey 8 GEO/Streams commands, and cross-origin HTTPS SSE end-to-end against Render (`singapore`) once approved, and consider Redis Pub/Sub SSE fan-out if scaling horizontally beyond one Web instance.

## Beginner Telugu glossary

- **Idempotency:** ఒకే request మళ్లీ వచ్చినా రెండో order సృష్టించకుండా మొదటి ఫలితాన్నే తిరిగి ఇవ్వడం.
- **Transaction:** database లో కొన్ని మార్పులు అన్నీ కలిసి పూర్తవడం లేదా ఏదీ వర్తించకపోవడం.
- **Row lock:** ఒకే order లేదా rider ను ఒకేసారి ఇద్దరు మార్చకుండా database కొద్దిసేపు నియంత్రించడం.
- **Queue:** పని వెంటనే చేయకుండా worker తరువాత తీసుకునే పనుల జాబితా.
- **SSE:** server నుండి browser కి ఒకే HTTP connection పై updates పంపడం.
- **HMAC:** shared secret ఉపయోగించి message మారలేదని తనిఖీ చేసే signature.
