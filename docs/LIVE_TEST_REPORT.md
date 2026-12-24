# Tomato Live - Live API & Deployment Verification Report

**Local Docker verification:** **PASS** (`24 December 2026`, Docker Compose `postgis/postgis:16-3.4-alpine` + `redis:7.4-alpine` + `tomatolive-app`)  
**Public cloud verification:** **PENDING USER APPROVAL** — no public URL has been provisioned yet.

## Verification matrix

| Requirement | Local Docker Compose Result | Public Deployment Status |
|---|---|---|
| `/actuator/health`, `/docs`, `/v3/api-docs` | **PASS** (`UP`, HTTP `200`, HTTP `200`) | Pending cloud deploy approval |
| CORS preflight (`Origin: http://localhost:5173`) | **PASS** (HTTP `200`) | Configured for `https://*.vercel.app` |
| Auth & role guards (`/api/auth/register`, `/login`, `403` isolation) | **PASS** (`BonusAndContractVerificationTest` + live HTTP) | Pending cloud deploy approval |
| Evaluator hook (`/api/eval/actors` + `X-Eval-Secret`) | **PASS** (`401/403` without secret, `201` with secret) | Disabled by default unless enabled |
| Authoritative pricing & idempotency (`POST /api/orders`) | **PASS** (server calculates totals; replay ok; `409` conflict) | Pending cloud deploy approval |
| Payment webhook (`POST /api/payments/webhook` + `whsec_aiopen_r2_test`) | **PASS** (rejects forgery, expiry, bad amount; idempotent `200`) | Pending cloud deploy approval |
| State machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`) | **PASS** (unpaid accept & backward transitions rejected) | Pending cloud deploy approval |
| Async dispatch + simultaneous accept race | **PASS** (`[200, 409]` on concurrent accept; 0 doubles) | Pending cloud deploy approval |
| Live SSE tracking (`/api/orders/{id}/track` + `/track-session`) | **PASS** (`initial_state`, `rider_location`, `eta_update` observed) | Pending cloud deploy approval |
| Grounded AI support (`POST /api/support/ask`) | **PASS** (`source=deterministic_grounded`, customer isolation `403`) | Pending cloud deploy approval |
| React + TypeScript Frontend (`frontend/`) | **PASS** (`2/2` Vitest + Vite production build `dist/`) | Ready for Vercel deploy upon approval |

## Next step before public verification

1. User approves target hosting plan (e.g., Render `render.yaml` or Azure for Students + Vercel) and `git commit`/`git push` of the audited changes.
2. Deploy Spring Boot backend + managed Postgres/PostGIS + Redis, verify public `/actuator/health` & `/docs`, then deploy `frontend/` to Vercel with `VITE_API_BASE_URL` pointing to the public HTTPS backend.
3. Re-run `scripts/simulate-load.py` and `verify_live_apis.py` against the public HTTPS URL.
