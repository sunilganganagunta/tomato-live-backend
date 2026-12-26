# Tomato Live - Verified Testing Report

**Validation date:** 26 December 2026
**Environment:** Windows 11 + WSL2 Ubuntu 24.04 (Docker 28.5.1, Compose v2), Eclipse Temurin `25.0.5.1` LTS, Apache Maven `3.9.9`, Node.js `v24.18.0` / npm `11.16.0`
**Project targets:** Java 25, Spring Boot `3.5.16`, React 19 + TypeScript + Vite 6 (`frontend/`)

## Current validation results

| Command / check | Result | Evidence |
|---|---|---|
| `mvn -B clean test package` | **PASS** (exit 0) | **38 tests**, 0 failures, 0 errors, 0 skipped; Java 25 fat JAR packaged |
| Testcontainers `-Pintegration-test verify` | **PASS** (exit 0) | **4 tests** (`CancelVsAcceptPostgresIT`, `PostgresPostgisIT`, `RiderGeoRedisIT`, `DispatchStreamRedisIT`), 0 failures |
| `frontend`: `npx vitest run` + `npm run build` | **PASS** (exit 0) | **5 Vitest tests** passed (`sse.test.ts` 2, `api.test.ts` 3) + TypeScript `tsc -b` & Vite `dist/` bundle (`36` modules) |
| Docker `tomato-live-backend:preflight` build | **PASS** (exit 0) | Built with Java 25 JRE (`app` non-root user); `frontend/node_modules` excluded via `.dockerignore` |
| Production-profile contract smoke (`verify_prod_contract.sh`) | **PASS** (exit 0) | `/actuator/health` `UP`, `/docs` + `/v3/api-docs` `200`, `X-Eval-Secret` guard, authoritative pricing + idempotency (`409`), HMAC forgery/stale/wrong-amount/replay, 4s smoke offer timeout + reassignment, 13-event SSE (`order_status`, `rider_location`, `eta_update`, `DELIVERED`), grounded AI support (`llm_used=false` + `403` guard), 8s smoke offline sweep (`2/2` offline) |
| Isolated `2.0 vCPU / 1 GiB` G1GC (`DB_POOL_MAX=15`) | **PASS** (local Docker) | **`200/200` assigned & `DELIVERED`**, `0` pending, `0` failed, `0` conflicts, **`0` duplicates, `0` capacity violations, `0` Hikari timeouts, `0` errors**, Redis `lag=0`/`pending=0`; Avg **`27.99 s`**, P95 **`36.55 s`**, Max `39.60 s`, Elapsed `89.56 s`, RSS `521–575.6 MiB` |
| Isolated `2.0 vCPU / 1 GiB` SerialGC (`DB_POOL_MAX=12`) | **PASS** (local Docker) | **`200/200` assigned & `DELIVERED`**, `0` pending, `0` duplicates/violations, `0` Hikari timeouts, `0` errors, Redis `lag=0`/`pending=0`; Avg `29.33 s`, P95 `37.23 s`, Elapsed `109.95 s`, RSS `447.4–479.4 MiB` |
| Render Free Demo `512 MB` check (`verify_free_demo_local.sh`) | **PASS** (local Docker) | Booted `--memory=512m` combined `Web + Worker` (`PORT=10000`, `SERVER_ADDRESS=0.0.0.0`, `DISPATCH_WORKER_ENABLED=true`, `EVAL_ACTORS_ENABLED=false`, passwordless `REDIS_URL=redis://...`, PostgreSQL `DATABASE_URL=postgresql://...`), verified `dispatch-workers` group init, async order dispatch offer + acceptance + RSS `< 512 MiB` |
| Render Blueprint validation (`verify_render_blueprint.sh`) | **PASS** (exit 0) | Validated Free Demo `render.yaml` (`singapore`, `web:free` `DISPATCH_WORKER_ENABLED=true`, `keyvalue:free` `persistenceMode: off`/`noeviction`, `postgres:free` PG 16) |
| Public Render Free Demo (`https://tomato-live-api-g7vo.onrender.com`) + Vercel E2E (`https://tomato-live-black.vercel.app`) | **PASS (Unprivileged Live E2E)** | Health/liveness/readiness (`200`, `414–481 ms`), `/v3/api-docs` & `/docs` (`200`), Vercel CORS isolation, `401` unauth, `403` `/api/eval/actors` & `ADMIN` signup, customer/restaurant/rider auth, menu RBAC, 10x concurrent idempotent orders (`10x201 -> 1 order`), `409 IDEMPOTENCY_CONFLICT`, `409 PAYMENT_REQUIRED`, `401` missing/forged/stale HMAC, Redis GEO + stale/future/cross-rider rejection, `deterministic_grounded` AI support, 3-event live HTTPS SSE (`PLACED -> CANCELLED`), browser Customer/Restaurant/Rider flows + `390x844` mobile layout, `0` OOM/5xx in Render logs (`~203 s` startup). *Live signed-webhook (`PAID -> DELIVERED`) requires private Render `PAYMENT_WEBHOOK_SECRET`.* |

### Surefire suite breakdown (38 tests)

| Test suite | Tests |
|---|---:|
| `BonusAndContractVerificationTest` | 3 |
| `ClientAddressResolverTest` | 2 |
| `RateLimitFilterTest` | 1 |
| `TokenBucketStoreTest` | 3 |
| `CloudServiceUrlsTest` | 6 |
| `DispatchEngineServicePruningTest` | 3 |
| `DispatchRaceIntegrationTest` | 6 |
| `EvalActorsAuthorizationTest` | 1 |
| `MenuPricingIntegrationTest` | 4 |
| `OrderStateMachineAndIdempotencyTest` | 3 |
| `PaymentWebhookSecurityTest` | 1 |
| `AiSupportPrivacyTest` | 2 |
| `RiderOfflineSweepJobTest` | 2 |
| `TrackingAndSupportIntegrationTest` | 1 |
| **Total** | **38 passed, 0 failed, 0 errors, 0 skipped** |

### Testcontainers Failsafe IT breakdown (4 tests against disposable PostGIS 16 & Redis 7.4)

- `CancelVsAcceptPostgresIT.concurrentCancellationAndOfferAcceptanceNeverDeadlocksOrLeaksCapacityOnPostgres`: **PASS**
- `DispatchStreamRedisIT.publishedDispatchMessageEntersPendingListAndAcknowledgementClearsIt`: **PASS**
- `PostgresPostgisIT.migratedPostgisDatabaseConnectsAndValidatesApplicationSchema`: **PASS** (verifies Flyway `V1` & `V2`, `postgis`, `ST_DWithin`, `idx_riders_geog`, `idx_restaurants_geog`)
- `RiderGeoRedisIT.findsNearbyRiderFromRedisGeoAndExcludesDistantRider`: **PASS**

### Latest Isolated Container Benchmark Output (`25–26 December 2026`, latest optimized build)

**Primary Recommended Configuration (`2.0 vCPU / 1 GiB`, `DB_POOL_MAX=15`, `JAVA_OPTS="-Xms256m -Xmx640m -XX:+UseG1GC"`):**
- Elapsed time: `89.56 s`, CPU `~197%–202%`, RSS `521–575.6 MiB / 1 GiB`, G1GC pauses: `47` (`923.7 ms` total, `131.7 ms` max)
- Total orders created & `DELIVERED`: **`200/200`**, Failed: `0`, Assigned: **`200`**, Pending: `0`, 409 conflicts: `0`
- Duplicate assignments: **`0`**, Rider capacity violations: **`0`**, Hikari timeouts: **`0`**, ERROR logs: **`0`**
- Redis Stream `tomatolive:dispatch:orders` (`dispatch-workers`): `entries-read = 200`, `pending = 0`, `lag = 0`
- Dispatch latency: Avg **`27,990.7 ms` (`27.99 s`)**, P95 **`36,548.6 ms` (`36.55 s`)**, Max `39,596.9 ms`

**SerialGC Comparison (`2.0 vCPU / 1 GiB`, `DB_POOL_MAX=12`, `JAVA_OPTS="-Xms256m -Xmx640m -XX:+UseSerialGC"`):**
- Elapsed time: `109.95 s`, RSS `447.4–479.4 MiB / 1 GiB` (`~96 MiB` lower RAM), SerialGC pauses: `55` (`1,565.4 ms` total, `121.6 ms` max)
- Orders created & `DELIVERED`: **`200/200`**, Pending: `0`, Duplicates: `0`, Capacity violations: `0`, Hikari timeouts: `0`, ERROR logs: `0`, Redis `lag = 0` / `pending = 0`
- Dispatch latency: Avg **`29,330.3 ms` (`29.33 s`)**, P95 **`37,226.5 ms` (`37.23 s`)**, Max `39,343.9 ms`

**Sub-2-vCPU Capacity Boundary (`0.5 vCPU` & `1.0 vCPU`, `1 GiB`, `DB_POOL_MAX=12`):**
- Under `simulate-load.py`'s unthrottled 100-thread `0.4s` polling (~`500` req/s target), `0.5 vCPU` (`57/180` assigned) and `1.0 vCPU` (`81/197` assigned) hit 100% container CPU saturation and Linux CFS scheduling delays inside Hikari transactions (`7–106` Hikari timeouts before the 35s simulator drain cutoff), with **`0` duplicate assignments and `0` rider capacity violations**. Allocate `2.0 vCPU / 1 GiB` for synthetic high-concurrency evaluation runs.

## Realistic Performance Notes

- Results above reflect a single-host Docker container setup on a Windows 11 / WSL2 developer laptop (`postgis/postgis:16-3.4-alpine` + `redis:7.4-alpine`). They verify concurrency safety, end-to-end queue drain, and single-instance JVM/pool behavior, **not** multi-region `50,000` orders/day production SLAs.
- External LLM provider integration (`AI_API_KEY`) was not invoked; AI support was verified on the grounded `deterministic_grounded` path.
