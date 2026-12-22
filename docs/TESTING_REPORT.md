# Tomato Live — Testing & Stress-Test Report

The automated JUnit suite below was rerun on the current codebase with `Java 25.0.5.1` and `Spring Boot 3.5.16`. The Docker Compose and load-test results in sections 2–3 are historical and were not rerun during this validation because the Docker engine was unavailable.

---

## 1. Automated JUnit 5 Suite (`mvn -B clean test`)

- **Command:** `mvn -B clean test`
- **Environment:** Eclipse Temurin `25.0.5.1`; Maven `3.9.9`
- **Result:** **19 / 19 passed** (`Failures: 0, Errors: 0, Skipped: 0`)
- **Package check:** `mvn -B package -DskipTests` — passed.
- **Whitespace check:** `git diff --check` — passed.
- **Warnings:** Spring Boot test `@MockBean` is deprecated for removal; Java 25 also reports Jansi restricted-native-access, Guava `Unsafe`, and dynamic Java-agent-loading warnings. No warning failed the build.
- **Database/Redis scope:** The automated suite uses H2 in PostgreSQL mode and mocked Redis. It does not replace verification against real PostgreSQL/PostGIS and Redis.
- **Test Classes:**
  1. `OrderStateMachineAndIdempotencyTest` (3 tests): Role/JWT/ownership enforcement, concurrent duplicate `Idempotency-Key` race (`6` threads -> `1` order created, payload mismatch -> `409`), payment-before-accept gate & illegal transitions.
  2. `PaymentWebhookSecurityTest` (1 test): Invalid signature (`401`), expired signature (`401`), wrong amount (`400`), valid signature (`200 PROCESSED`), duplicate delivery (`200 ALREADY_PROCESSED`), tampered replay (`409`).
  3. `DispatchRaceIntegrationTest` (6 tests): Two riders accepting same order (`1` winner), single rider exceeding capacity (`2/3` succeed), timeout vs accept race, duplicate dispatch events, offline rider rejection, and `100` riders / `300` orders concurrent dispatch.
  4. `TrackingAndSupportIntegrationTest` (1 test): Full lifecycle (`POST /api/riders/{id}/location`, stale ping `409`, order -> pay -> accept -> ready -> offer -> accept -> pickup -> `/api/support/ask` deterministic fallback and ownership check -> deliver -> terminal-order SSE status and ETA snapshot).
  5. `BonusAndContractVerificationTest` (3 tests): `/v3/api-docs`, `/docs`, `/actuator/health`, Bonus 1 batch compatibility, and `ProductionSecurityValidator` secret checks.
  6. `CloudServiceUrlsTest` (5 tests): Cloud Postgres and Redis URL conversion, TLS handling, unchanged local JDBC URLs, and malformed database URL rejection.

---

## 2. Live Docker Compose Verification (`PostgreSQL 16 + PostGIS 3.4 + Redis 7.4`)

- **Flyway & Spatial Schema:** `V1__init_schema.sql` applied cleanly (`installed_rank=1`, `success=true`), `PostGIS 3.4 USE_GEOS=1 USE_PROJ=1 USE_STATS=1`, `20` tables in `public` schema.
- **Health & OpenAPI:** `/actuator/health` (`UP`, `db: UP`, `redis: 7.4.12 UP`, `dispatchWorker: PONG`), `/docs` (`200`), `/v3/api-docs` (`200`).
- **Redis GEO & Consumer Group:** Provisioned riders indexed immediately in `tomatolive:riders:geo`; `dispatch-workers` consumer group active with `pending: 0`, `lag: 0`.
- **Resilience & Edge-Case Scenarios:**
  - **Simultaneous Rider Acceptance (6 concurrent threads):** `[409, 200, 409, 409, 409, 409]` -> **1 winner, 0 double assignments**.
  - **Duplicate Redis Stream Messages (`XADD` duplicate `orderId`):** Created exactly **1** `PENDING` offer.
  - **Expired Offer & Next-Rider Selection:** Expiring offer 1 triggered `OfferTimeoutWorker` to dispatch to rider 2 automatically; late accept on offer 1 returned **`409`**.
  - **Worker Restart Recovery (`docker compose restart app`):** API recovered and dispatched pending order cleanly.
  - **Redis Temporary Interruption (`docker compose pause redis` -> `READY` -> `unpause`):** `POST /api/orders/{id}/status` (`READY`) returned `200` non-blocking while Redis was paused; PostgreSQL `dispatch_jobs` outbox automatically dispatched the order once Redis unpaused.

---

## 3. Load & Concurrent Dispatch Stress-Test Results (Real PostgreSQL + Redis)

| Scenario | Total Orders | Created | READY | Assigned | Delivered | Pending | Expired Offers | Retried Jobs | Failed / DLQ | Avg Latency | P95 Latency | Max Latency | Total Time | Duplicate Assignments | Capacity Violations |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **100 orders / 100 riders** | 100 | 100 | 100 | 100 | 100 | 0 | 0 | 0 | 0 / 0 | 14,692.9 ms | 21,602.4 ms | 22,043.2 ms | 29.67 s | **0** | **0** |
| **200 orders / 100 riders** | 200 | 200 | 200 | 200 | 200 | 0 | 0 | 0 | 0 / 0 | 6,060.4 ms | 10,884.6 ms | 11,558.3 ms | 20.81 s | **0** | **0** |
| **300 orders / 100 riders** | 300 | 300 | 300 | 300 | 300 | 0 | 0 | 0 | 0 / 0 | 5,286.3 ms | 8,480.1 ms | 9,126.7 ms | 18.68 s | **0** | **0** |

- **Final Redis Queue State (`tomatolive:dispatch:orders` / `dispatch-workers`):** `pending: 0`, `lag: 0`, `entries-read: 607`.

### Honest Performance Limitations
- The `100x100`, `200x100`, and `300x100` runs prove burst concurrency safety and correctness (`0` double assignments, `0` capacity violations) on a single Docker host. They do **not** alone prove sustained 50,000 orders/day multi-region production SLA without multi-day soak testing and external managed DB/Redis sizing.
- Initial warm-up latency on the first `100x100` burst (`avg 14.69 s`) reflects JVM/HikariCP/Hibernate cold-start and client polling intervals, improving to `avg 5.29 s` (`P95 8.48 s`) on the `300x100` burst once warmed up.
