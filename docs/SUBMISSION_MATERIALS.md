# Tomato Live — Resume & Hackathon Submission Materials

---

## 1. Resume Project Entry

**Project Title:** Tomato Live — Real-Time Order Dispatch and Tracking Backend  
**Tech Stack:** Java 21, Spring Boot 3.3, Spring Security (JWT/RBAC), PostgreSQL 16 + PostGIS, Flyway, Redis (GEO & Streams), Server-Sent Events (SSE), JUnit 5, Docker, GitHub Actions

- Architected a modular-monolith food delivery backend in Java 21 / Spring Boot 3 with PostgreSQL/PostGIS, Flyway migrations, and asynchronous Redis Streams consumer-group workers (`DispatchStreamWorker`, `OfferTimeoutWorker`).
- Eliminated double rider assignments and capacity overflows under concurrent load using PostgreSQL `FOR UPDATE` row locking, atomic conditional capacity updates, and partial unique indexes (`0` duplicate assignments and `0` capacity violations across 300 concurrent orders / 100 riders).
- Built high-frequency 5-second rider GPS tracking in Redis GEO with a 60-second offline sweep, selective DB history persistence, and order-scoped SSE live tracking with dynamic distance/surge ETA updates.
- Implemented idempotent `POST /api/orders`, raw-body HMAC-SHA256 payment webhook verification with timestamp/replay protection, token-bucket rate limiting, and a tool-grounded AI customer support assistant with deterministic fallback.

---

## 2. Hackathon Submission Descriptions

### 100-Word Summary
Tomato Live is a production-style food delivery dispatch and live tracking backend built with Java 21, Spring Boot 3, PostgreSQL/PostGIS, and Redis. It solves the hardest reliability challenges in delivery systems: idempotent order creation, raw-body HMAC-SHA256 payment verification, non-blocking asynchronous rider dispatch via Redis Streams, and zero-double-assignment concurrency safety enforced by PostgreSQL row locks and partial unique constraints. Riders stream 5-second GPS updates to Redis GEO, customers receive real-time status and ETA updates over Server-Sent Events (SSE), and an AI support assistant answers order and delay questions strictly from verified backend tools.

### 250-Word Explanation
**Problem Statement:** Real-time food delivery backends fail when concurrent `READY` orders trigger race conditions, 5-second GPS pings overwhelm relational databases, or support chatbots fabricate delivery statuses.  
**Innovation & Technical Implementation:** Tomato Live uses a modular-monolith architecture pairing Redis for speed (Redis GEO for nearest-rider lookup and Redis Streams for decoupled dispatch queues) with PostgreSQL as the final ACID authority. Marking an order `READY` persists a transactional outbox job and publishes to Redis Streams `AFTER_COMMIT`, returning immediately. `DispatchStreamWorker` spreads offers fairly across nearby idle riders using pending-offer fan-out scoring, batch compatibility, and surge awareness, while `OfferTimeoutWorker` re-dispatches expired 30-second offers. Acceptance locks the offer, order, and rider rows (`FOR UPDATE`), reserves capacity atomically, and relies on a partial unique index to make double assignments impossible. Customer tracking streams live `order_status`, `rider_location`, and `eta_update` events via SSE, and `POST /api/support/ask` runs 6 authorized backend tools and a deterministic delay classifier with explicit LLM-vs-fallback attribution.  
**Impact, Limitations & Future Scope:** Verified against real PostgreSQL 16/PostGIS and Redis 7.4 containers with 100/200/300-order concurrent stress runs (`0` duplicate assignments, `0` capacity violations) plus worker-restart and Redis-interruption recovery. Current ETA uses Haversine distance rather than live road traffic APIs, and 50,000 orders/day requires multi-node cloud load testing.

---

## 3. Final Submission Checklist

- [x] **GitHub URL:** https://github.com/sunilganganagunta/tomato-live-backend (public repository created 22 December 2026, after the 21 December 2026 00:00 IST cutoff)
- [ ] **Live API URL:** Not deployed. A free Render blueprint is in `render.yaml`, and it is not applied until hosting spend is approved. The free tier sleeps and its Postgres expires before 31 January 2027.
- [x] **README:** [README.md](../README.md)
- [x] **Architecture & Docs:** [ARCHITECTURE.md](../ARCHITECTURE.md), [API_DOCUMENTATION.md](API_DOCUMENTATION.md), [DATABASE_SCHEMA.md](DATABASE_SCHEMA.md), [DISPATCH_ALGORITHM.md](DISPATCH_ALGORITHM.md), [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md)
- [x] **Demo Presentation & Script:** [docs/PRESENTATION.md](PRESENTATION.md), [docs/WALKTHROUGH.md](WALKTHROUGH.md)
- [x] **Screenshots & Demo Script:** `docs/screenshots/` + `docs/DEMO_SCRIPT.md`
- [x] **Testing Report & Checklist:** `docs/TESTING_REPORT.md`, [docs/EVALUATION_CHECKLIST.md](EVALUATION_CHECKLIST.md)
- [x] **Interview Preparation:** [docs/INTERVIEW_QUESTIONS.md](INTERVIEW_QUESTIONS.md)
