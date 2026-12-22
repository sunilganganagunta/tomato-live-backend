# Tomato Live — 20-Minute Hackathon Presentation (12 Slides + Speaker Script)

---

## Slide Deck Outline

### Slide 1: Title & Team Information
- **Title:** Tomato Live — Real-Time Order Dispatch & Live Tracking Backend
- **Subtitle:** AI-First Backend Engineering Hackathon | Solo Developer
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
- PostgreSQL 16 + PostGIS 3.4 + Flyway (`V1__init_schema.sql`)
- Redis 7.4 (GEO + Streams Consumer Groups + DLQ)
- Server-Sent Events (`SseEmitter`) + OpenAPI 3 (`/docs`) + Docker Compose + GitHub Actions

### Slide 6: Database Design
- 16 domain tables (plus PostGIS spatial tables = 20 total in `public` schema).
- Key constraints: `uq_active_assignment_per_order`, `uq_rider_offers_one_pending_per_order`, `uq_idempotency_customer_key`, `CHECK (active_order_count <= capacity)`, `payment_webhook_events.event_id UNIQUE`.

### Slide 7: Asynchronous Dispatch Algorithm
- `POST /api/orders/{id}/status` (`READY`) commits DB outbox row and returns in ~30–40 ms.
- `AFTER_COMMIT` publishes to Redis Stream -> `DispatchStreamWorker` -> Redis GEO lookup -> pending-offer fan-out scoring + batch & surge awareness -> 30s `PENDING` offer -> `OfferTimeoutWorker` (1s sweep) re-dispatches expired offers.

### Slide 8: Rider Assignment & Concurrency Safety
- `OfferManagementService.acceptOffer` locks `rider_offers`, `orders`, and `riders` rows (`FOR UPDATE`).
- Atomic capacity SQL update (`WHERE active_order_count < capacity`).
- Partial unique index guarantees zero double active assignments even under simultaneous races.

### Slide 9: Real-Time Tracking & Dynamic ETA
- `GET /api/orders/{id}/track` (`text/event-stream`) validates customer ownership.
- Sends initial snapshot (`order_status`, `rider_location`, `eta_update`) and pushes live updates on every 5s location ping or status change.
- Haversine distance + configurable speed (`25 km/h`) + prep time + surge multiplier (`1.15x`).

### Slide 10: Payment Security & Grounded AI Support
- Webhook: raw-body `HMAC-SHA256`, constant-time compare, 300s replay window, amount match, unique `event_id`.
- AI Support: 6 backend tools (`getOrderDetails`, `getOrderStatus`, `getRiderLocation`, `getOrderETA`, `getOrderTimeline`, `classifyDelayReason`) with explicit `llm_used` flag and deterministic grounded fallback.

### Slide 11: Performance & Test Results
- 14/14 JUnit 5 integration & race tests passing.
- Verified on real PostgreSQL 16/PostGIS + Redis 7.4 Docker Compose across 100, 200, and 300 concurrent orders with 100 riders: **0 duplicate assignments, 0 capacity violations, 0 dead-letter jobs**, plus worker restart and Redis pause/unpause recovery.

### Slide 12: Limitations & Future Improvements
- **Current scope:** Verified on local Docker Compose (`300` concurrent orders / `100` riders); 50,000 orders/day requires multi-instance load validation and managed cloud Postgres/Redis.
- **Future:** Road-network routing API for traffic-aware ETA, Redis Cluster, read replicas for ops analytics.

---

## 20-Minute Spoken Script

- **0:00–2:00 (Introduction):** Introduce Tomato Live, why delivery dispatch is a classic concurrency + geospatial problem, and why a modular monolith beats premature microservices for solo-dev velocity and transactional clarity.
- **2:00–4:00 (Problem & Solution):** Walk through the 4 pain points (double orders, double assignments, 5s GPS write amplification, AI hallucinations) and our 2-layer architecture (Redis for speed/queueing, PostgreSQL for correctness).
- **4:00–7:00 (Architecture):** Trace the flow on Slide 4 from `POST /api/orders` -> `payment.succeeded` webhook -> `READY` -> Redis Streams -> Rider Accept -> SSE Track.
- **7:00–11:00 (Backend Implementation):** Explain `OrderStateMachine`, `DispatchEngineService` (including our pending-offer fan-out fix), `OfferManagementService` (`FOR UPDATE` + atomic capacity), `PaymentWebhookService` (raw `byte[]` HMAC), and `SupportToolsService`.
- **11:00–16:00 (Live Demonstration):** Show Swagger `/docs`, `/actuator/health`, `POST /api/eval/actors`, `POST /api/orders` idempotency, signed webhook, `READY` async offer, `accept` race returning one `200` and `409`s, SSE stream, and `/api/support/ask`.
- **16:00–18:00 (Stress-Test & Recovery Results):** Present the 100/200/300-order real Postgres+Redis metrics, worker restart test, and Redis pause/unpause outbox recovery.
- **18:00–20:00 (Conclusion & Q&A):** Summarize honest limitations (Haversine ETA fallback, local vs cloud verification) and open for questions.
