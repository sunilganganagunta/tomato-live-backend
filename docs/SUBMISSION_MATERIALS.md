# Tomato Live — Resume & Hackathon Submission Materials

> These summaries describe implemented source code, not a verified public production service. The latest audit passed the Java 25 Maven tests and package build; Docker, real PostgreSQL/Redis, public APIs, and load performance remain unverified.

---

## 1. Resume Project Entry

**Project Title:** Tomato Live — Real-Time Order Dispatch and Tracking Backend  
**Tech Stack:** Java 25, Spring Boot 3.5, Spring Security (JWT/RBAC), PostgreSQL 16 + PostGIS (configured), Flyway, Redis GEO/Streams (configured), Server-Sent Events (SSE), JUnit 5, Docker, GitHub Actions

- Architected a modular-monolith food delivery backend in Java 25 / Spring Boot 3 with PostgreSQL/PostGIS, Flyway migrations, and asynchronous Redis Streams consumer-group workers (`DispatchStreamWorker`, `OfferTimeoutWorker`).
- Implemented assignment safeguards using PostgreSQL `FOR UPDATE` row locking, atomic conditional capacity updates, and partial unique indexes. Automated concurrency tests use the H2 test profile; no live PostgreSQL/Redis load figures are claimed in this audit.
- Built high-frequency 5-second rider GPS tracking in Redis GEO with a 60-second offline sweep, selective DB history persistence, and order-scoped SSE live tracking with dynamic distance/surge ETA updates.
- Implemented idempotent `POST /api/orders`, raw-body HMAC-SHA256 payment webhook verification with timestamp/replay protection, token-bucket rate limiting, and a tool-grounded AI customer support assistant with deterministic fallback.

---

## 2. Hackathon Submission Descriptions

### 100-Word Summary
Tomato Live is a food-delivery dispatch and tracking backend implemented with Java 25, Spring Boot 3, PostgreSQL/PostGIS, and Redis. It addresses reliability concerns including idempotent order creation, signed payment-webhook verification, asynchronous rider dispatch, and concurrent assignment safety using database row locks and constraints. Rider coordinates are indexed in Redis GEO, while dispatch jobs use Redis Streams and a PostgreSQL recovery record. Customers can receive status, location, and ETA updates over Server-Sent Events. Customer support uses authorized backend tools with a deterministic fallback and an optional LLM provider. The Java 25 test suite passes; real infrastructure and public deployment remain unverified.

### 250-Word Explanation
**Problem Statement:** Real-time food delivery backends fail when concurrent `READY` orders trigger race conditions, 5-second GPS pings overwhelm relational databases, or support chatbots fabricate delivery statuses.  
**Innovation & Technical Implementation:** Tomato Live uses a modular-monolith architecture pairing Redis for speed (Redis GEO for nearest-rider lookup and Redis Streams for decoupled dispatch queues) with PostgreSQL as the final ACID authority. Marking an order `READY` persists a transactional outbox job and publishes to Redis Streams `AFTER_COMMIT`, returning immediately. `DispatchStreamWorker` spreads offers fairly across nearby idle riders using pending-offer fan-out scoring, batch compatibility, and surge awareness, while `OfferTimeoutWorker` re-dispatches expired 30-second offers. Acceptance locks the offer, order, and rider rows (`FOR UPDATE`), reserves capacity atomically, and relies on a partial unique index to make double assignments impossible. Customer tracking streams live `order_status`, `rider_location`, and `eta_update` events via SSE, and `POST /api/support/ask` runs 6 authorized backend tools and a deterministic delay classifier with explicit LLM-vs-fallback attribution.  
**Validation, Limitations & Future Scope:** The clean Java 25 Maven test suite passed 28/28 and packaging passed; tests use H2 and mocked Redis. Docker's Linux engine is unavailable, so real database/Redis behavior, public endpoints, and stress-test figures are not claimed. ETA uses Haversine distance rather than live road traffic data. Multi-instance throughput requires a bounded load test against the intended cloud services.

---

## 3. Final Submission Checklist

- [x] **GitHub URL:** https://github.com/sunilganganagunta/tomato-live-backend
- [ ] **Live API URL:** No public URL is verified. A paid Render proposal is prepared in `render.yaml` but has not been applied; explicit approval and billing review are required.
- [x] **README:** [README.md](../README.md)
- [x] **Architecture & Docs:** [ARCHITECTURE.md](../ARCHITECTURE.md), [API_DOCUMENTATION.md](API_DOCUMENTATION.md), [DATABASE_SCHEMA.md](DATABASE_SCHEMA.md), [DISPATCH_ALGORITHM.md](DISPATCH_ALGORITHM.md), [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md)
- [x] **Demo Presentation & Script:** [docs/PRESENTATION.md](PRESENTATION.md), [docs/WALKTHROUGH.md](WALKTHROUGH.md), [docs/DEMO_CHECKLIST.md](DEMO_CHECKLIST.md)
- [x] **Screenshots & Demo Script:** `docs/DEMO_SCRIPT.md` (older screenshots are not current verification evidence)
- [x] **Testing Report & Checklist:** `docs/TESTING_REPORT.md`, [docs/EVALUATION_CHECKLIST.md](EVALUATION_CHECKLIST.md)
- [x] **Interview Preparation:** [docs/INTERVIEW_QUESTIONS.md](INTERVIEW_QUESTIONS.md)
