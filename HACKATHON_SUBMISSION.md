# Tomato Live - Hackathon Submission

## Project title

**Tomato Live: Order Dispatch and Live Tracking Backend**

## Problem statement

Food-delivery systems must accept orders safely, match ready orders to nearby available riders, prevent duplicate assignments when requests race, and keep customers informed as deliveries move. Frequent GPS updates and background retries also need to avoid overwhelming the database.

## Proposed solution

Tomato Live is a Java/Spring Boot backend that models the order lifecycle, uses PostgreSQL as the authoritative store, and uses Redis-compatible features for rider location search and asynchronous dispatch. It provides JWT-protected APIs, idempotent order creation, a signed payment-webhook path, timed rider offers, SSE tracking, ETA estimates, and customer support grounded in backend order data.

## What is implemented

- Customer, restaurant, rider, and admin roles with JWT authentication and ownership checks.
- Idempotency-key-based order creation and a validated order state machine.
- HMAC-SHA256 webhook signature verification, timestamp tolerance, and duplicate event handling.
- Redis GEO rider lookup and Redis Streams dispatch worker code.
- Expiring offers, capacity reservation, row locking, and database uniqueness constraints.
- Rider location updates, offline detection, SSE event streaming, and deterministic ETA calculation.
- Support tools that read authorized order data, with a deterministic fallback and an optional OpenAI-compatible provider.
- OpenAPI documentation and actuator health endpoint.

These are source-code capabilities; the live cloud deployment and real provider integrations have not been verified.

## Architecture

The project is a modular monolith: one Spring Boot service contains the HTTP API and scheduled workers. PostgreSQL/PostGIS stores orders, payments, assignments, and audit records. Redis GEO is used for fast nearby-rider lookup; Redis Streams queues dispatch work. The database uses transactions, row locks, checks, and partial unique indexes for assignment correctness.

See [ARCHITECTURE.md](ARCHITECTURE.md) and the generated [architecture diagram](.github/modernize/assessment/engines/facts/architecture-diagram.md).

## Innovation and engineering choices

- Durable PostgreSQL dispatch jobs complement Redis Streams so queued work can be retried after temporary Redis/worker failures.
- Rider acceptance uses database locks and constraints as the final correctness boundary rather than trusting a cache lock.
- High-frequency coordinates are kept in Redis GEO; history is persisted selectively.
- Support responses include structured backend state and a deterministic fallback; optional model-generated prose is not treated as authoritative.

## Main technical challenges

1. Handling concurrent retries without creating duplicate orders.
2. Ensuring two riders cannot accept the same order or exceed capacity.
3. Decoupling dispatch from the restaurant's HTTP response while retaining recovery paths.
4. Verifying payment notifications without trusting client-supplied payloads.
5. Restricting order and tracking data to authorized users.

## Performance and scalability

No current Docker, managed-database, public-API, or load-test results are claimed. The latest clean Java 25 test suite has 28 passing tests, but it uses H2 and mocked Redis. Load figures written in older repository notes were not reproduced in this audit and are excluded as verified results.

Known scale limits include in-memory SSE subscriber state, a single service as the proposed starting point, and straight-line Haversine ETA instead of road-routing data. Multi-instance SSE fan-out and sustained production capacity need separate design and measurement.

## Security

- Passwords use BCrypt; JWTs carry role and actor identity.
- Service methods enforce resource ownership and allowed role transitions.
- Payment webhooks verify timestamp freshness and HMAC-SHA256 over the exact raw body bytes, reject replays, and deduplicate event IDs.
- Production startup rejects missing, placeholder, weak, or reused secrets; evaluator actor creation additionally requires its own secret and remains disabled by default.
- The evaluation endpoint has a bounded per-instance IP rate limit. Forwarded addresses are trusted only behind explicitly configured trusted proxy CIDRs.
- Browser SSE uses a short-lived HttpOnly cookie scoped to one order's tracking path; JWTs are not placed in query strings.
- Optional LLM requests are given a minimized, allowlisted order context. Exact-location questions use the deterministic local answer.
- No real payment provider or external LLM provider was configured or tested in this validation.

## Verified results

- Java 25.0.5.1 with Maven 3.9.9: `mvn -B clean test package` passed **32/32** tests (`0` failures, `0` errors, `0` skipped) and built `tomato-live-backend-1.0.0.jar`.
- Isolated Testcontainers suite (`mvn -B -Pintegration-test ... verify`): passed **3/3** (`PostgresPostgisIT`, `RiderGeoRedisIT`, `DispatchStreamRedisIT`) against real `postgis/postgis:16-3.4-alpine` and `redis:7.4-alpine`.
- React + TypeScript + Vite frontend (`frontend/`): `npm test` passed **2/2** Vitest tests and `npm run build` compiled production assets cleanly.
- Docker Compose live API & stress simulations (`24 December 2026`):
  - Full contract & security check passed (eval actors, idempotency, HMAC webhook verification + replay rejection, concurrent offer accept `[200, 409]`, SSE tracking + ETA, deterministic AI support, CORS preflight).
  - 30s offer timeout (`409 OFFER_EXPIRED` + reassignment), 60s offline exclusion (`>76s`), and AI delay classification (`RIDER_ASSIGNMENT_DELAY`, `NO_RIDER_AVAILABLE`) verified live.
  - Isolated 200-order simulation: `200` created, `200/200` assigned in `38.45 s`, `0` pending, `0` failed, `0` duplicate assignments, `0` capacity violations.
  - Isolated 300-order / 100-rider 120s stress simulation: `300` created, `300/300` assigned in `129.67 s`, `0` pending, `0` failed, `0` duplicate assignments, `0` capacity violations, avg **`481.4 ms`**, P95 **`1,071.0 ms`**, max **`2,659.6 ms`**.
- Public cloud deployment (backend + Vercel frontend): prepared and ready, awaiting explicit user approval to commit/push and provision resources.

See [docs/TESTING_REPORT.md](docs/TESTING_REPORT.md) for full details and [docs/LIVE_TEST_REPORT.md](docs/LIVE_TEST_REPORT.md) for public readiness.

## Three-line submission summary

Tomato Live is an event-driven food delivery dispatch and live-tracking platform built with Java 25, Spring Boot 3, PostgreSQL/PostGIS, Redis GEO/Streams, and a React + TypeScript frontend. It protects concurrency under load using atomic PostgreSQL row locks, idempotency keys, 30-second expiring rider offers, and capacity constraints with zero double assignments. Real-time Server-Sent Events stream rider coordinates and dynamic ETAs alongside HMAC-SHA256 webhook verification and tool-grounded AI customer support.

## URLs

- GitHub: https://github.com/sunilganganagunta/tomato-live-backend
- Repository eligibility: public; GitHub creation timestamp **2026-12-22 14:27:48 IST**, after the required cutoff. The pushed `main` commit is `ed639649d1aa52891913b01928ada1f1a4a99c0a`; current local work is uncommitted and is not included in that pushed commit.
- Local Swagger UI after a successful local startup: `http://localhost:8080/docs`
- Live backend: **No public URL has been verified.**
- Live Swagger: **Not available until a deployment is approved, created, and tested.**

## Beginner-friendly explanation

Think of PostgreSQL as the official notebook for orders and rider assignments. Redis is the fast scratchpad for current rider locations and a queue of dispatch work. The application writes the important order changes to the notebook first, then workers use the queue to find a rider. This helps the API respond quickly without letting two riders claim the same order.
