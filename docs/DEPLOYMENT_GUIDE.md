# Tomato Live — Deployment Guide & Cloud Hosting Comparison

## 1. Hosting Requirements
Tomato Live requires:
- Java 25 / Docker container runtime (`PORT` env binding)
- PostgreSQL 16 with **PostGIS** extension (`CREATE EXTENSION IF NOT EXISTS postgis;`)
- Redis 7+ (supports `GEOADD`, `GEORADIUS`, `XADD`, `XREADGROUP`, `XACK`, `XCLAIM`)
- Persistent HTTPS endpoint without buffering on `GET /api/orders/{id}/track` (SSE)
- Continuous background worker execution (`@Scheduled` inside the same Spring Boot container when `DISPATCH_WORKER_ENABLED=true`)

## 2. Cloud Provider Comparison (2026)

| Provider | Docker & Spring Boot | Managed Postgres + PostGIS | Managed Redis | Approximate Cost (Always-On) | Notes |
|---|---|---|---|---|---|
| **Railway** | Native `Dockerfile` deploy | Native PostgreSQL plugin; PostGIS supported via `CREATE EXTENSION postgis;` | Native Redis service | Free trial ($5 credit, sleeps on idle); Hobby $5/mo + usage; always-on full stack ~$35–$43/mo | Easiest single-project setup with private networking |
| **Render** | Native `Dockerfile` deploy | Managed PostgreSQL supports PostGIS | Managed Valkey/Redis | Free tier spins down (15m idle) & DB expires in 30 days; Starter always-on ~$23+/mo (Web $7 + PG $6 + Key-Value $10) | Good low-cost always-on starter option |
| **Fly.io** | Native `Dockerfile` via `flyctl` | Managed Postgres supports PostGIS | Upstash Redis integration | Pay-per-second machines (~$6.70/mo 1 GB RAM) + PG (~$4+ dev / $38+ prod) + Upstash Redis (PAYG or $10/mo) | Low latency; note Fly Free allowances require verified billing |

> **Round 2 decision (22 December 2026):** Use the Render Blueprint in [render.yaml](../render.yaml) only after you approve it. The file pins `plan: free` for the API, PostgreSQL 16, and Key Value so it does not select a paid plan by accident. That $0 path does **not** satisfy “public until 31 January 2027”: the free web service sleeps after 15 idle minutes (the dispatch worker stops while it sleeps) and the free Postgres database expires 30 days after creation. Railway Hobby is a $5 monthly minimum, then extra CPU and RAM charges with no fixed cap, so it is a poor choice until a spend limit is set. Fly.io’s trial is $1 for 7 days and then requires a card. The reliable low-cost choice, once you approve the spend, is Render with a non-sleeping web service (`starter`, $7/month), Postgres plan `0.1c-256mb` or larger so it does not expire, and the free Key Value instance if a smoke test shows `GEOADD` and `XREADGROUP` work. Do not apply `render.yaml` until that approval, because changing `plan: free` to a paid plan starts billing.

## 3. Single-Service vs. Split-Worker Mode

By default, Tomato Live runs **both HTTP/SSE and background workers** (`DispatchStreamWorker`, `OfferTimeoutWorker`, `RiderOfflineSweepJob`) in one container (`DISPATCH_WORKER_ENABLED=true`).
- **Scaling horizontally:** Because all state transitions use PostgreSQL `FOR UPDATE SKIP LOCKED` and Redis Stream Consumer Groups (`dispatch-workers`), running 2 replicas works safely without duplicate processing, OR you can run an API-only replica with `DISPATCH_WORKER_ENABLED=false` alongside a dedicated worker instance with `DISPATCH_WORKER_ENABLED=true`.

## 4. Required Production Environment Variables

Configure via your hosting provider's Secret Manager (never commit `.env` or `.env.production`):

```env
SPRING_PROFILES_ACTIVE=production
DATABASE_URL=jdbc:postgresql://<HOST>:<PORT>/<DB_NAME>?sslmode=require
DATABASE_USERNAME=<DB_USER>
DATABASE_PASSWORD=<DB_PASSWORD>
REDIS_HOST=<REDIS_HOST>
REDIS_PORT=<REDIS_PORT>
REDIS_PASSWORD=<REDIS_PASSWORD>
REDIS_SSL=true

# Generate JWT_SECRET in the host dashboard (openssl rand -hex 32). Never commit it.
JWT_SECRET=<64-char-hex-secret>
# Published evaluation secret. Allowed in production only while EVAL_ACTORS_ENABLED=true.
PAYMENT_WEBHOOK_SECRET=<evaluator-provided-test-secret>
# Round 2 evaluator: keep this true until 31 January 2027, then set false.
EVAL_ACTORS_ENABLED=true
DISPATCH_WORKER_ENABLED=true
CORS_ALLOWED_ORIGINS=https://your-frontend.example.com

# Optional AI LLM key (omit to use deterministic grounded fallback)
AI_API_KEY=
```

> `ProductionSecurityValidator` prevents the `production` profile from booting if `JWT_SECRET` or `PAYMENT_WEBHOOK_SECRET` are missing, too short, or match local placeholder secrets (or the test webhook secret while `EVAL_ACTORS_ENABLED=false`).

> **Public deployment safety:** When enabled, `/api/eval/actors` is unauthenticated and is not covered by the application rate limiter; a single request can create up to 1,200 actors and return their JWTs. Keep it disabled or restrict access except when an evaluator explicitly requires it. The published evaluation webhook key is for testing only and must not be used for real payment notifications.

`CloudServiceUrls` runs at startup. If `DATABASE_URL` begins with `postgres://` or `postgresql://`, it rewrites that URL to a JDBC URL and copies the user and password into `DATABASE_USERNAME` and `DATABASE_PASSWORD`. If `REDIS_URL` begins with `redis://` or `rediss://`, it fills `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD`, and `REDIS_SSL`. A value that is already `jdbc:postgresql://` is not changed.

## 5. Post-Deployment Verification Commands

```bash
curl -sS https://<PUBLIC_URL>/actuator/health
curl -sS -o /dev/null -w "%{http_code}\n" -L https://<PUBLIC_URL>/docs
curl -sS -o /dev/null -w "%{http_code}\n" https://<PUBLIC_URL>/v3/api-docs
```
