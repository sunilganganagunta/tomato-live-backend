# Tomato Live — 20-Minute Hackathon Presentation (12 Slides + Speaker Script)

---

## Slide Deck Outline

### Slide 1: Title
- **Title:** Tomato Live — Real-Time Order Dispatch & Live Tracking Backend
- **Subtitle:** AI-Assisted Food Delivery Backend
- **Stack:** Java 25, Spring Boot 3.5, PostgreSQL 16 + PostGIS, Redis GEO & Streams, SSE

### Slide 2: Problem Statement
- Food delivery backends break under concurrency:
  1. Duplicate order submissions when mobile networks retry.
  2. Double-assigning one order to two riders during simultaneous clicks.
  3. Exceeding rider bag capacity under surge demand.
  4. Database overload from 5-second rider GPS pings.
  5. AI support chatbots hallucinating fake delivery statuses.

### Slide 3: Proposed Solution
- A clean **modular monolith** with **asynchronous Redis Streams workers** and **PostgreSQL ACID invariants**.
- Fast non-blocking HTTP APIs + real-time SSE tracking + deterministic tool-grounded AI support.

### Slide 4: System Architecture
- Diagram: Clients -> JWT/RateLimit Filters -> Modular Spring Boot API -> PostgreSQL (Source of Truth) + Redis GEO (5s GPS) + Redis Streams (Async Dispatch) -> SSE & AI Support.

### Slide 5: Technology Stack
- Java 25 + Spring Boot 3.5.16 + Spring Security (JWT, BCrypt, RBAC)
- Local Compose declares PostgreSQL 16 + PostGIS 3.4 + Flyway (`V1__init_schema.sql`)
- Local Compose declares Redis 7.4 (GEO + Streams Consumer Groups + DLQ)
- Server-Sent Events (`SseEmitter`) + OpenAPI 3 (`/docs`) + Docker Compose + GitHub Actions

### Slide 6: Database Design
- 16 application tables are defined in the initial migration; PostGIS may add its own spatial metadata tables at runtime.
- Key constraints: `uq_active_assignment_per_order`, `uq_rider_offers_one_pending_per_order`, `uq_idempotency_customer_key`, `CHECK (active_order_count <= capacity)`, `payment_webhook_events.event_id UNIQUE`.

### Slide 7: Asynchronous Dispatch Algorithm
- `POST /api/orders/{id}/status` (`READY`) commits a database outbox row before asynchronous dispatch; no current response-latency measurement is claimed.
- `AFTER_COMMIT` publishes to Redis Stream -> `DispatchStreamWorker` -> Redis GEO lookup -> pending-offer fan-out scoring + batch & surge awareness -> 30s `PENDING` offer -> `OfferTimeoutWorker` (1s sweep) re-dispatches expired offers.

### Slide 8: Rider Assignment & Concurrency Safety
- `OfferManagementService.acceptOffer` locks `rider_offers`, `orders`, and `riders` rows (`FOR UPDATE`).
- Atomic capacity SQL update (`WHERE active_order_count < capacity`).
- Partial unique index guarantees zero double active assignments even under simultaneous races.

### Slide 9: Real-Time Tracking & Dynamic ETA
- `GET /api/orders/{id}/track` (`text/event-stream`) validates customer ownership.
- Sends an initial snapshot (`order_status`, `rider_location`, `eta_update`) and pushes events when relevant location or status changes occur. A periodic heartbeat is not implemented.
- Haversine distance + configurable speed (`25 km/h`) + prep time + surge multiplier (`1.15x`).

### Slide 10: Payment Security & Grounded AI Support
- Webhook: raw-body `HMAC-SHA256`, constant-time compare, 300s replay window, amount match, unique `event_id`.
- AI Support: 6 backend tools (`getOrderDetails`, `getOrderStatus`, `getRiderLocation`, `getOrderETA`, `getOrderTimeline`, `classifyDelayReason`) with explicit `llm_used` flag and deterministic grounded fallback.

### Slide 11: Verified Tests and Build
- Java 25 Maven test suite: **28/28 passed**, 0 failures, 0 errors, 0 skipped.
- Maven package check passed. Tests use H2 and mocked Redis; they do not prove real PostgreSQL/PostGIS or Redis behavior.
- Docker engine, live HTTP endpoints, and performance tests were not verified in the latest audit.

### Slide 12: Limitations & Future Improvements
- **Current scope:** Docker Linux engine unavailable; no public backend URL or verified load result.
- **Known limits:** SSE subscriber state is in-memory and has no periodic heartbeat; ETA uses straight-line distance. The limiter is per instance, external provider AI is unverified, and Docker/real Redis/PostgreSQL/public traffic have not been verified.
- **Security controls:** Evaluator actor provisioning needs a separate secret and per-IP rate limit, is bounded in memory, and is off by default in production. Browser SSE uses an order-scoped short-lived HttpOnly cookie rather than a JWT query parameter.
- **Future:** Verify real Postgres/Redis and public SSE reconnection behavior, then run a bounded load test before making capacity claims.

---

## 20-Minute Spoken Script

- **0:00–2:00 (Introduction):** Introduce Tomato Live, why delivery dispatch is a classic concurrency + geospatial problem, and why a modular monolith beats premature microservices for solo-dev velocity and transactional clarity.
- **2:00–4:00 (Problem & Solution):** Walk through the 4 pain points (double orders, double assignments, 5s GPS write amplification, AI hallucinations) and our 2-layer architecture (Redis for speed/queueing, PostgreSQL for correctness).
- **4:00–7:00 (Architecture):** Trace the flow on Slide 4 from `POST /api/orders` -> `payment.succeeded` webhook -> `READY` -> Redis Streams -> Rider Accept -> SSE Track.
- **7:00–11:00 (Backend Implementation):** Explain `OrderStateMachine`, `DispatchEngineService` (including our pending-offer fan-out fix), `OfferManagementService` (`FOR UPDATE` + atomic capacity), `PaymentWebhookService` (raw `byte[]` HMAC), and `SupportToolsService`.
- **11:00–16:00 (Demonstration, only if services are actually running):** Show Swagger `/docs`, `/actuator/health`, order idempotency, a signed local test webhook, async offer, authorized SSE using its scoped cookie, and support fallback. Actor provisioning requires the evaluation secret and should remain off on public production unless needed.
- **16:00–18:00 (Verified Results):** Present the 28 passing Java 25 tests and package result, then explain that Docker, real Postgres/Redis, public endpoints, and load tests remain unverified.
- **18:00–20:00 (Conclusion & Q&A):** Summarize honest limitations (Haversine ETA fallback, local vs cloud verification) and open for questions.
