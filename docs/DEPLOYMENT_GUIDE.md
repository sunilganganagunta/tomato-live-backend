# Tomato Live — Deployment Guide & Cloud Hosting Comparison

## 1. Hosting Requirements
Tomato Live requires:
- Java 21 / Docker container runtime (`PORT` env binding)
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

> **Recommendation for Hackathon Demo:** Railway Hobby ($5/mo + metered usage) or Render Starter (~$23/mo always-on), or split managed free tiers (e.g., Neon/Supabase Postgres with PostGIS + Upstash Redis + Render/Fly container) if minimizing spend. **Do not use Render's free web tier for live SSE demos if cold-start delays (15m sleep) or Redis free-tier eviction would disrupt evaluation.**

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

# Generate strong secrets (e.g., openssl rand -hex 32)
JWT_SECRET=<64-char-hex-secret>
PAYMENT_WEBHOOK_SECRET=<whsec_generated_secret>

EVAL_ACTORS_ENABLED=false
DISPATCH_WORKER_ENABLED=true
CORS_ALLOWED_ORIGINS=https://your-frontend.example.com

# Optional AI LLM key (omit to use deterministic grounded fallback)
AI_API_KEY=
```

> `ProductionSecurityValidator` prevents the `production` profile from booting if `JWT_SECRET` or `PAYMENT_WEBHOOK_SECRET` are missing, too short, or match local placeholder secrets (or the test webhook secret while `EVAL_ACTORS_ENABLED=false`).

## 5. Post-Deployment Verification Commands

```bash
curl -sS https://<PUBLIC_URL>/actuator/health
curl -sS -o /dev/null -w "%{http_code}\n" -L https://<PUBLIC_URL>/docs
curl -sS -o /dev/null -w "%{http_code}\n" https://<PUBLIC_URL>/v3/api-docs
```
