# Tomato Live - Render Deployment Plan & Guide

## Status and approval boundary (26 December 2026)

- **Vercel Frontend:** Deployed at `https://tomato-live-black.vercel.app` (`VITE_API_BASE_URL` unset until the backend URL exists).
- **Local Verification:** Complete (`38/38` Surefire tests, `4/4` Testcontainers PostGIS `16.4` / Redis `7.4` ITs, `5/5` frontend Vitest + Vite build, 8 production-profile Docker contract checks, Actuator health/readiness probes, `512 MB` Free Demo combined Web+Worker verification, and `200/200` `G1GC` & `SerialGC` `2.0 vCPU` container benchmarks).
- **Public Backend Status:** **PENDING ACCOUNT-OWNER APPROVAL.** No Render services, databases, Key Value instances, or billing details have been created. *(Historical note: prior GCP Cloud Run / Supabase / Aiven preparation was superseded by switching to Render Free Demo.)*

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

## Step-by-Step Render Free Demo Deployment (After Explicit Approval)

1. Approve committing and pushing the reviewed workspace changes to GitHub `main` (`https://github.com/sunilganganagunta/tomato-live-backend`) so Render reads the updated `render.yaml` and `META-INF/spring.factories`.
2. In the Render Dashboard (**New -> Blueprint**), connect `https://github.com/sunilganganagunta/tomato-live-backend` (`main`, `autoDeployTrigger: "off"`) using a Free/Hobby workspace (`$0/mo`; confirm no paid instance is selected).
3. Monitor `tomato-live-postgres` (Free PG 16) and `tomato-live-redis` (Free Key Value, Valkey 8) creation in `singapore`, then verify `tomato-live-api` (Free Docker Web) builds `Dockerfile`, runs Flyway `V1` (`CREATE EXTENSION IF NOT EXISTS postgis;`) + `V2`, initializes Redis Stream group `dispatch-workers`, and passes `/actuator/health` (`200 {"status":"UP"}`).
4. Run public verification (`verify_public_cloud.sh` with `BASE_URL=https://tomato-live-api.onrender.com`, verifying health, `/docs`, `/v3/api-docs`, `/api/eval/actors` disabled `403`, `/api/auth/register` + `/api/auth/login`, idempotent orders, invalid HMAC rejection, and Vercel CORS).
5. Connect the Vercel frontend (`frontend/`):
   ```powershell
   vercel env add VITE_API_BASE_URL production   # set to https://tomato-live-api.onrender.com (no trailing slash)
   vercel --prod
   ```
6. Verify `https://tomato-live-black.vercel.app` end-to-end over HTTPS (first request after 15+ min idle takes ~30–60 s while Render Free Web wakes up).
