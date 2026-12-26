# Tomato Live — Resume & Hackathon Submission Materials

> **Status (26 December 2026):** Local build, automated test suites (`38/38` Surefire, `4/4` Testcontainers, `5/5` frontend Vitest), Docker prod-contract checks, and `200/200` concurrent container benchmarks are verified and passing, **and the public stack is LIVE and verified**: Render Free Demo API at `https://tomato-live-api-g7vo.onrender.com` (`singapore`, `$0/month`: Docker `tomato-live-api` + Free PostgreSQL `16.16`/PostGIS + Free Key Value Valkey `8.1.13`) connected to the Vercel SPA at `https://tomato-live-black.vercel.app`.

---

## 1. Resume Project Entry

**Project Title:** Tomato Live — Real-Time Order Dispatch and Live Tracking Backend
**Tech Stack:** Java 25, Spring Boot 3.5.16, Spring Security (JWT/RBAC), PostgreSQL 16 + PostGIS, Flyway, Redis GEO & Streams, Server-Sent Events (SSE), React/TypeScript/Vite (`frontend/`), Docker, JUnit 5, Testcontainers

- Architected a modular-monolith food delivery backend in Java 25 / Spring Boot 3.5.16 with PostgreSQL 16 + PostGIS, Flyway migrations (`V1`–`V2`), and asynchronous Redis Streams consumer-group workers (`DispatchStreamWorker`, `OfferTimeoutWorker`).
- Prevented double assignments and rider capacity overflow under concurrency using ordered `FOR UPDATE` row locks (`rider_offers -> orders -> riders`), atomic SQL capacity reservation, `uq_active_assignment_per_order` partial unique index, and a 3-thread batch dispatch worker with transaction-synchronized in-flight slot reservations.
- Optimized high-frequency rider GPS ingestion and offer polling (cached `JwtParser`, shared non-blocking `XREADGROUP`, pipelined Redis GEO/TTL updates, DTO offer projections, and 3 s / 100 m PostgreSQL write throttling), passing **`200/200` concurrent orders across `100` moving riders** on `2.0 vCPU / 1 GiB` (`G1GC`, `DB_POOL_MAX=15`, Avg `27.99 s`, P95 `36.55 s`, `0` Hikari timeouts, `0` duplicates/capacity violations).
- Built cross-origin live SSE tracking (`order_status`, `rider_location`, `eta_update`), raw-body HMAC-SHA256 payment webhook verification with replay protection, and a 6-tool grounded AI support endpoint with deterministic fallback.

---

## 2. Hackathon Submission Descriptions

### 100-Word Summary
Tomato Live is a Java 25 / Spring Boot order dispatch and live tracking backend backed by PostgreSQL + PostGIS and Redis GEO + Streams. It enforces idempotent order creation, raw-body HMAC-SHA256 webhook verification with replay protection, strict state-machine transitions, and ACID concurrency safety using row locks and partial unique indexes. Background consumer-group workers dispatch ready orders via expiring 30-second rider offers while live SSE streams push order status, coordinates, and dynamic ETAs. Verified locally with 38 unit/MVC tests, 4 Testcontainers ITs, 5 frontend tests, and 200/200 benchmarks, and deployed live on Render Free Demo (`https://tomato-live-api-g7vo.onrender.com`) + Vercel (`https://tomato-live-black.vercel.app`).

### 250-Word Explanation
**Problem Statement:** Real-time food delivery backends fail when concurrent `READY` orders trigger double-assignment races, high-frequency rider pings saturate PostgreSQL `COMMIT` throughput, or support bots hallucinate order states.
**Innovation & Technical Implementation:** Tomato Live pairs Redis (GEO for nearest-rider discovery and Streams consumer groups for async dispatch) with PostgreSQL + PostGIS as the authoritative ACID store. Marking an order `READY` persists an outbox job and publishes `AFTER_COMMIT` to Redis Streams. `DispatchStreamWorker` consumes batches concurrently while `DispatchEngineService` ranks riders by distance, pending-offer fan-out, batch compatibility, and surge demand ratios with transaction-synchronized slot guards. `OfferManagementService` serializes acceptance and `OfferTimeoutWorker` expiry with `FOR UPDATE` locks and unique active assignment indexes. Rider pings update Redis GEO, 90s online keys, and live SSE subscribers immediately while throttling redundant PostgreSQL writes; `RiderOfflineSweepJob` removes silent riders after 60s. Customers track orders via `fetch`-backed SSE (`order_status`, `rider_location`, `eta_update`) and query `/api/support/ask` backed by 6 authorized tools and deterministic delay classification.
**Validation & Deployment Status:** Verified `38/38` Surefire tests, `4/4` Testcontainers PostGIS/Redis ITs, `5/5` frontend Vitest + Vite build, 8 production-profile Docker contract/security checks & strategy probe checks, and **`200/200` orders assigned & delivered** under `100` moving riders (`G1GC`, Avg `27.99 s`, P95 `36.55 s`, `0` duplicates/violations/Hikari timeouts). Deployed live on Vercel (`https://tomato-live-black.vercel.app`) wired to Render Free Demo (`https://tomato-live-api-g7vo.onrender.com`, PostgreSQL `16.16` + PostGIS & Valkey `8.1.13`, `singapore`) with live health probes, CORS, auth, 10x concurrent idempotent orders, Redis GEO, grounded AI support, and HTTPS SSE verified.

---

## 3. Final Submission Checklist

- [x] **GitHub URL:** https://github.com/sunilganganagunta/tomato-live-backend (`main` commit `94a5757`)
- [x] **Frontend URL:** https://tomato-live-black.vercel.app (`VITE_API_BASE_URL=https://tomato-live-api-g7vo.onrender.com`)
- [x] **Live Backend URL:** https://tomato-live-api-g7vo.onrender.com (Render Free Demo `singapore`; Swagger `/docs`, OpenAPI `/v3/api-docs`, Health `/actuator/health`)
- [x] **README & Architecture:** [README.md](../README.md), [ARCHITECTURE.md](../ARCHITECTURE.md), [API_DOCUMENTATION.md](API_DOCUMENTATION.md), [DATABASE_SCHEMA.md](DATABASE_SCHEMA.md), [DISPATCH_ALGORITHM.md](DISPATCH_ALGORITHM.md)
- [x] **Deployment & Test Reports:** [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md), [TESTING_REPORT.md](TESTING_REPORT.md), [KNOWN_LIMITATIONS.md](KNOWN_LIMITATIONS.md)
- [x] **Walkthrough & Interview Prep:** [WALKTHROUGH.md](WALKTHROUGH.md) (with Telugu glossary), [INTERVIEW_QUESTIONS.md](INTERVIEW_QUESTIONS.md), [PRESENTATION.md](PRESENTATION.md)
