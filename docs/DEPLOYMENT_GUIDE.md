# Tomato Live - Render Deployment Plan & Guide

## Status and Deployed Topology (26 December 2026)

- **Vercel Frontend (Live):** `https://tomato-live-black.vercel.app` (`VITE_API_BASE_URL=https://tomato-live-api-g7vo.onrender.com`, Production Config)
- **Render Backend (Live Free Demo):** `https://tomato-live-api-g7vo.onrender.com` (Blueprint `exs-dcnuluec6qcc73eiep90`, service `tomato-live-api`, commit `94a5757`, `$0/month` `singapore`)
- **Live Probes & Docs:** `https://tomato-live-api-g7vo.onrender.com/actuator/health`, `/actuator/health/liveness`, `/actuator/health/readiness`, `/docs`, `/v3/api-docs` (all verified HTTP `200`).
- **Verification Status:** Complete locally (`38/38` Surefire, `4/4` Testcontainers, `5/5` Vitest + Vite build, `8/8` Docker prod contract checks, `512 MB` Free Demo E2E, `200/200` `G1GC` & `SerialGC` benchmarks) and verified live on Render + Vercel across health probes, OpenAPI/Swagger, CORS isolation, `/api/eval/actors` (`403`) & `ADMIN` signup (`403`) blocks, 10x concurrent idempotent orders (`10x201`), unpaid gate (`409`), forged/stale HMAC rejection (`401`), Redis GEO pings, grounded AI support (`deterministic_grounded`), live HTTPS SSE streaming, and real browser customer/restaurant/rider UI flows. Live signed-payment acceptance (`POST /api/payments/webhook` -> `ACCEPTED -> READY -> DELIVERED`) requires the private Render-generated `PAYMENT_WEBHOOK_SECRET`.

---

## Primary Render Free Demo Architecture ([render.yaml](../render.yaml))

The active [render.yaml](../render.yaml) Blueprint deploys a temporary **\$0/month Free Demo** in Render's **`singapore`** region over private networking (`ipAllowList: []`):

| Service (`render.yaml`) | Render Resource Type | Plan | Free-Tier Specs & Role |
|---|---|---|---|
| **Frontend SPA** | Vercel Hobby | `free` (\$0/mo) | Live at `https://tomato-live-black.vercel.app`; cross-origin SSE uses `fetch` `ReadableStream` with Bearer auth (`frontend/src/lib/sse.ts`). |
| **`tomato-live-api`** | Render Docker Web Service (`runtime: docker`) | `free` (\$0/mo) | **Unified Web + Worker JVM** (`512 MB` RAM, fractional shared CPU, `750` workspace instance hrs/mo). Binds `0.0.0.0:$PORT` (`SERVER_ADDRESS=0.0.0.0`), healthCheck `/actuator/health`, `DISPATCH_WORKER_ENABLED=true`, `EVAL_ACTORS_ENABLED=false`, `JAVA_OPTS="-Xms128m -Xmx240m -XX:MaxMetaspaceSize=128m -XX:+UseSerialGC"`, `DB_POOL_MAX=8`. |
| **`tomato-live-postgres`** | Render Postgres 16 + PostGIS | `free` (\$0/mo) | **256 MB RAM, 1 GB fixed SSD, 100 connections**. Flyway `V1` executes `CREATE EXTENSION IF NOT EXISTS postgis;` using Render-provisioned credentials. **Expires strictly 30 days after creation.** |
| **`tomato-live-redis`** | Render Key Value (Valkey 8) | `free` (\$0/mo) | **25 MB RAM, 50 connections**, `maxmemoryPolicy: noeviction`, `persistenceMode: off`. Runs Valkey 8 with full Redis Streams (`XADD`, `XGROUP`, `XREADGROUP`, `XACK`, `XCLAIM`, `XPENDING`) and GEO (`GEOADD`, `GEORADIUS`) compatibility. |

---

## Official Render Free-Tier Capability & Limitation Verification

Verified against Render's official documentation ([Deploy for Free](https://render.com/docs/free), [Render Postgres](https://render.com/docs/postgresql), [Render Key Value](https://render.com/docs/key-value), [Blueprint YAML Reference](https://render.com/docs/blueprint-spec)):

1. **Free Web Service Spin-Down Pauses Workers & Tracking:**
   - Render Free Web Services **spin down after 15 minutes** without inbound traffic (~30–60 s cold start on wake-up) and share `750` free instance hours/month, `5 GB` workspace outbound bandwidth, and `500` build pipeline minutes/month.
   - **Impact on Tomato Live:** When idle-sleeping, the in-JVM `DispatchStreamWorker`, `OfferTimeoutWorker`, and `RiderOfflineSweepJob` threads stop and open SSE streams terminate until the next HTTP request wakes the container. Because no credit card is required to deploy `$0` free services, exceeding free workspace limits suspends builds/services without charging you (paid overages apply only if a payment method is attached).
2. **Free PostgreSQL 30-Day Expiration & No Automated Backups:**
   - Free Render Postgres instances **expire strictly 30 days after creation**, followed by a **14-day grace period** to upgrade before permanent deletion, with no automated backups and fixed 1 GB SSD (`diskSizeGB` omitted in `render.yaml`).
   - PostGIS (`CREATE EXTENSION IF NOT EXISTS postgis;`) is supported on PostgreSQL 13+ (including PostgreSQL 16 Free) in `singapore`.
3. **Free Key Value (`persistenceMode: off`) & Recovery Guarantees:**
   - Render Free Key Value instances store data **strictly in memory** (`25 MB` RAM, `50` connections; `persistenceMode: off`): any restart, maintenance, or upgrade clears cached keys.
   - **Data-loss mitigation in Tomato Live:** `OrderService` persists `dispatch_jobs` in PostgreSQL before `AFTER_COMMIT` Redis Stream publish; on Valkey restart, `DispatchStreamWorker` catches `NOGROUP`, recreates `dispatch-workers`, and `recoverAndRetryJobs()` replays due `QUEUED`/`EXHAUSTED` rows from Postgres. Meanwhile `RiderGeoService` falls back transparently to PostgreSQL (`findEligibleOnlineRiders`) whenever Redis GEO is empty until riders send their next location ping.
4. **No Duplicate Schedulers & Concurrency Safety:**
   - `@EnableScheduling` appears once in `TomatoLiveApplication`; all 5 `@Scheduled(fixedDelay = ...)` jobs (`DispatchStreamWorker` poll/retry/PEL reclaim, `OfferTimeoutWorker` expiry, and `RiderOfflineSweepJob.sweepScheduledOfflineRiders()`) check `properties.getDispatch().isWorkerEnabled()` and use `fixedDelay` (never overlapping within the JVM).
   - PostgreSQL row locks (`FOR UPDATE`, `FOR UPDATE SKIP LOCKED`), `uq_active_assignment_per_order`, `uq_rider_offers_one_pending_per_order`, and Redis Streams Consumer Groups protect against double assignments across retries or rolling restarts.
5. **URL & Environment Wiring:**
   - `META-INF/spring.factories` registers `CloudServiceUrlEnvironmentPostProcessor`, converting Render's internal `postgresql://...` (`DATABASE_URL`) and passwordless internal `redis://...` (`REDIS_URL`) automatically.

---

## Optional Paid Continuous Upgrade Paths (Documented Separately; Not Active)

| Configuration | Services & Plans | Est. Monthly Cost | When Needed / Notes |
|---|---|---:|---|
| **1. Free Demo (Active `render.yaml`)** | Unified `web` (`free`, `DISPATCH_WORKER_ENABLED=true`) + `postgres` (`free`) + `keyvalue` (`free`, `persistenceMode: off`) | **\$0/month** *(limits apply)* | Best for `$0` hackathon/student evaluation; requires accepting 15-min spin-down, 30-day DB expiration, and volatile 25 MB cache. |
| **2. Budget Continuous (Manual / Paid Upgrade)** | `web` (`starter` 512 MB, `\$7`, `DISPATCH_WORKER_ENABLED=true`) + `postgres` (`basic-256mb` + `1 GB`, `\$6.30`) + `keyvalue` (`256mb`, `\$10`) *(or separate `\$7` `starter` Worker)* | **~\$23.30/month** *(or `\$30.30/mo` with split worker)* | Eliminates 15-min sleep, 30-day DB expiry, and cache wipe (`journal-snapshot`), though `512 MB` Starter Web RAM still constrains synthetic burst loads. |
| **3. Separated High-Headroom Production** | `web` (`1c-2g`, `\$25`, `DISPATCH_WORKER_ENABLED=false`) + `worker` (`starter`, `\$7`, `DISPATCH_WORKER_ENABLED=true`) + `postgres` (`0.5c-1g` + `1 GB`, `\$19.30`) + `keyvalue` (`256mb`, `\$10`) | **~\$61.30/month** *(before tax/egress)* | Continuous Web + isolated Worker (zero duplicate schedulers), 2 GB Web RAM headroom, 1 GB Postgres RAM, persistent Valkey 8 (`journal-snapshot`). |

---

## Local Evaluation vs. Production Security Rules

- **Production (`SPRING_PROFILES_ACTIVE=production`):** Keep **`EVAL_ACTORS_ENABLED=false`**, let Render `generateValue: true` generate CSPRNG `JWT_SECRET` and `PAYMENT_WEBHOOK_SECRET` values, keep `ipAllowList: []` (private internal network only) on `postgres` and `keyvalue`, and **never** use `whsec_aiopen_r2_test` in production (`ProductionSecurityValidator` rejects startup if `EVAL_ACTORS_ENABLED=false` with `whsec_aiopen_r2_test`).
- **Local Docker Evaluation Only:** Local `docker-compose.yml` + `.env` remain untouched for local testing, benchmarks, and `EVAL_ACTORS_ENABLED=true` evaluation fixtures.

---

## Live Render Free Demo Execution Notes (26 December 2026)

1. Blueprint deployed from GitHub `main` (`https://github.com/sunilganganagunta/tomato-live-backend`, commit `94a5757`, `autoDeployTrigger: "off"`).
2. Provisioned `tomato-live-postgres` (PostgreSQL `16.16`, `singapore`, Free), `tomato-live-redis` (Valkey `8.1.13`, `singapore`, Free, `persistenceMode: off`), and `tomato-live-api` (`Free`, `Docker`, `512 MB` RAM limit, `0.15 CPU` limit). Initial Maven Docker build + deploy finished in `7m 57s`; Spring Boot cold startup completed in `203.005 s` after Flyway `V1` (`CREATE EXTENSION IF NOT EXISTS postgis;`) + `V2` (`5.733 s`) and `DispatchStreamWorker` consumer group initialization (`dispatch-workers` on `tomatolive:dispatch:orders`), with `0` `OutOfMemoryError`, `0` restarts, `0` Hikari timeouts, and `0` unhandled `500` errors.
3. Vercel Production (`tomato-live`) configured with `VITE_API_BASE_URL=https://tomato-live-api-g7vo.onrender.com` and redeployed to `https://tomato-live-black.vercel.app`.
4. To execute the full signed-payment-through-delivery smoke test against Render without exposing secrets in Git/chat, set `PAYMENT_WEBHOOK_SECRET` privately from your Render Dashboard in an isolated local shell and run:
   ```bash
   BASE_URL=https://tomato-live-api-g7vo.onrender.com bash verify_public_cloud.sh
   ```
