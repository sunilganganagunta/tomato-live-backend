# Tomato Live - Verified Testing Report

**Validation date:** 24 December 2026
**Environment:** Windows 11 + WSL2 Ubuntu 24.04 (Docker 28.5.1, Compose v2), Eclipse Temurin `25.0.5.1` LTS, Apache Maven `3.9.9`, Node.js `v24.18.0` / npm `11.16.0`
**Project targets:** Java 25, Spring Boot `3.5.16`, React 19 + TypeScript + Vite 6 (`frontend/`)

## Current validation results

| Command / check | Result | Evidence |
|---|---|---|
| `mvn -B clean test package` | **PASS** (exit 0) | **32 tests**, 0 failures, 0 errors, 0 skipped; Java 25 fat JAR packaged |
| Testcontainers `-Pintegration-test verify` | **PASS** (exit 0) | **3 tests** (`PostgresPostgisIT`, `RiderGeoRedisIT`, `DispatchStreamRedisIT`), 0 failures |
| `frontend`: `npm test && npm run build` | **PASS** (exit 0) | **2 Vitest tests** passed + TypeScript `tsc -b` & Vite `dist/` bundle succeeded |
| `docker compose up -d` | **PASS** (exit 0) | `tomatolive-postgres` (`postgis:16-3.4-alpine`), `tomatolive-redis` (`7.4-alpine`), `tomatolive-api` `UP` |
| Live API & Security verification (`verify_live_apis.py`) | **PASS** (exit 0) | Eval auth, idempotency, HMAC webhooks + replay, state machine, concurrent accept `[200,409]`, SSE, grounded AI support, CORS `200` |
| 30s Timeout, 60s Offline & AI Delay (`verify_scenarios_5_6.py`) | **PASS** (exit 0) | 30s offer timeout + late `409 OFFER_EXPIRED` + reassignment, `>76s` offline rider exclusion, `RIDER_ASSIGNMENT_DELAY` & `NO_RIDER_AVAILABLE` |
| Isolated 200-Order / 100-Rider simulation (`--lat 22.5726 --lng 88.3639`) | **PASS** (local Docker) | **`200/200` assigned in `38.45 s`**, `0` pending, `0` failed, **`0` duplicates, `0` capacity violations** |
| Isolated 300-Order / 100-Rider 120s stress (`--stress --lat 17.3850 --lng 78.4867`) | **PASS** (local Docker) | **`300/300` assigned in `129.67 s`**, `0` pending, `0` failed, **`0` duplicates, `0` capacity violations**, avg **`481.4 ms`**, max **`2,659.6 ms`** |
| `production` profile container check | **PASS** | Booted with `SPRING_PROFILES_ACTIVE=production`, `EVAL_ACTORS_ENABLED=true`, `WEBHOOK_SECRET=whsec_aiopen_r2_test`; `/actuator/health` returned `UP` |
| Public HTTPS URL & Vercel deploy | **PENDING USER APPROVAL** | No cloud resources provisioned or public URL tested without explicit approval |

### Surefire suite breakdown (32 tests, `target/surefire-reports/*.txt`)

| Test suite | Tests |
|---|---:|
| `BonusAndContractVerificationTest` | 3 |
| `ClientAddressResolverTest` | 2 |
| `RateLimitFilterTest` | 1 |
| `TokenBucketStoreTest` | 3 |
| `CloudServiceUrlsTest` | 5 |
| `DispatchRaceIntegrationTest` | 6 |
| `EvalActorsAuthorizationTest` | 1 |
| `MenuPricingIntegrationTest` | 4 |
| `OrderStateMachineAndIdempotencyTest` | 3 |
| `PaymentWebhookSecurityTest` | 1 |
| `AiSupportPrivacyTest` | 2 |
| `TrackingAndSupportIntegrationTest` | 1 |
| **Total** | **32 passed, 0 failed, 0 errors, 0 skipped** |

### Testcontainers Failsafe IT breakdown (3 tests against disposable PostGIS 16 & Redis 7.4)

- `DispatchStreamRedisIT.publishedDispatchMessageEntersPendingListAndAcknowledgementClearsIt`: **PASS**
- `PostgresPostgisIT.migratedPostgisDatabaseConnectsAndValidatesApplicationSchema`: **PASS** (verifies Flyway `V1` & `V2`, `postgis`, `ST_DWithin`, `idx_riders_geog`, `idx_restaurants_geog`)
- `RiderGeoRedisIT.findsNearbyRiderFromRedisGeoAndExcludesDistantRider`: **PASS**

### Real Docker Compose Load & Concurrency Output (`24 December 2026`, isolated city coordinates)

**Isolated 200-Order Simulation (`--orders 200 --riders 100 --lat 22.5726 --lng 88.3639`):**
- Elapsed time: `38.45 s`
- Total orders created: `200`, Failed: `0`
- Orders successfully assigned: `200`, Still pending: `0`
- Acceptance conflicts (409): `0`, Duplicate assignments: `0`, Rider capacity violations: `0`
- Dispatch latency: Avg `19,810.8 ms`, P95 `26,369.6 ms`, Max `27,372.1 ms`

**Isolated 300-Order / 100-Rider Stress Simulation (`--stress --lat 17.3850 --lng 78.4867`, 120s window):**
- Elapsed time: `129.67 s`
- Total orders created: `300`, Failed: `0`
- Orders successfully assigned: `300`, Still pending: `0`
- Acceptance conflicts (409): `0`, Duplicate assignments: `0`, Rider capacity violations: `0`
- Dispatch latency: Avg **`481.4 ms`**, P95 **`1,071.0 ms`**, Max **`2,659.6 ms`**
- Database & Redis Invariants: `duplicate_active_assignments = 0`, `rider_capacity_violations = 0`, Redis Stream `tomatolive:dispatch:orders` (`dispatch-workers`) `pending = 0`, `lag = 0`

> **Root-cause note on earlier non-isolated run (`198/200` + `301` carryover):** In the earlier non-isolated run, sequential runs shared Bengaluru `(12.9716, 77.5946)` within the 60s rider online TTL window. Idle riders from the preceding script remained eligible in Redis GEO, received initial offers (34 expired after 30s), pushed 2 orders past the 200-order batch's 35s drain timer, and 1 leftover order was subsequently picked up by a rider from the next run (`301`). Running each batch in an isolated geofenced zone (`--lat`/`--lng`) eliminated cross-test rider overlap completely (`200/200` and `300/300`).

## Realistic Performance Notes

- Results above reflect a single-host Docker Compose setup on a developer laptop (WSL2 + PostgreSQL 16/PostGIS + Redis 7.4). They verify concurrency safety and end-to-end async queue drain under 300 orders / 100 riders, **not** multi-region 50,000 orders/day production SLAs.
- External LLM provider integration (`AI_API_KEY`) was not invoked; AI support was verified on the grounded `deterministic_grounded` path.
