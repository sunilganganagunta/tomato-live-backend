# Tomato Live - Deployment Plan and Guide

## Status and approval boundary

No hosting account was provisioned without approval, and no billable cloud resource or public deployment has been created yet. Local Docker Compose validation (PostgreSQL 16 + PostGIS 3.4, Redis 7.4, Java 25 Spring Boot service) and Testcontainers isolated IT verification are complete and passing. Deployment still requires explicit user approval for GitHub push and cloud provisioning.

## Hosting comparison

Prices below are published USD estimates (Render/Railway/Fly.io/Azure for Students consulted 22–24 December 2026). Actual cost depends on region, traffic, storage, tax, and provider billing changes.

| Provider | Java 25 Docker | PostgreSQL/PostGIS | Redis-compatible service | Persistence / availability | Cost and trade-offs |
|---|---|---|---|---|---|
| **Azure for Students (authenticated CLI detected; token refresh needed)** | Azure Container Apps (always-free monthly grant: 180k vCPU-s, 360k GiB-s, 2M HTTP reqs) | Azure Database for PostgreSQL Flexible Server (`B1ms`: 1 vCore, 2 GiB RAM ~$12.40/mo + SSD; `CREATE EXTENSION postgis;` supported) | Azure Managed Redis (`Balanced B0` 1-node ~$11.68/mo) or Azure Cache Basic C0 (~$16–$20/mo); both billed hourly | Uses existing **$100 annual student credit** (no card required); stays online while credit remains | **\$0 out-of-pocket** while covered by the \$100 student credit (~**\$27–\$35/mo** credit draw; enough through 31 Jan 2027). Requires `az login --tenant "2a063feb-b549-4f0d-a75a-56a12869e9ec" --scope "https://management.core.windows.net//.default"` and approval. |
| **Vercel (Frontend SPA)** | N/A (Frontend `frontend/`) | Connects to backend HTTPS URL via `VITE_API_BASE_URL` | Connects via backend API | Hobby plan **$0/month**, global HTTPS, SPA routing via `frontend/vercel.json` | **$0/month**. Does not host Java backend or databases. |
| **Render** | Docker web service supports the existing Dockerfile | Managed Postgres; PostGIS extension is supported | Managed Key Value runs Valkey 8, not Redis 7.4 | Paid Postgres storage and paid Key Value persistence; free web sleeps after 15 idle minutes and free Postgres expires after 30 days | Proposed baseline is about **$54.30/month** plus traffic/tax. Simplest integrated option; Redis command compatibility must be smoke-tested. |
| **Railway** | Docker deployments supported | PostgreSQL service; confirm PostGIS extension support before selecting the service | Redis service/template available | Free services sleep after 5-10 minutes; paid Hobby services remain active while in good standing. Volumes persist, but usage and egress are metered. | Example continuous workload estimate: **about $70-$75/month (₹6,300-₹6,750)** for API (1 vCPU/2 GB), small PG/cache services, modest storage and egress. Approximation only; actual billing is usage-based, with the Hobby credit applied according to current plan rules. |
| **Fly.io** | Docker/Machines supported | Managed Postgres is available; confirm PostGIS and backup features for the selected plan | Separate Redis-compatible provider required; version and charges vary | Machines and volumes persist while configured; a small Postgres plan may pause or have connection/backup limits, unlike a production HA database | Example baseline estimate **about $55-$70/month (₹4,950-₹6,300)** using a 2-GB API machine, 1-GB managed PG, small external Redis and modest storage/egress. Region and Redis-provider prices vary. |
| **AWS Lightsail VM + Compose** | Docker Engine on a Linux VM can run the Java 25 image | Self-managed PostGIS container; choose a PostGIS-enabled PostgreSQL image | Self-managed Redis 7.4 container can pin the expected version | Persistent VM SSD plus Compose named volumes; snapshots are **$0.05/GB-month**. One VM is a single failure domain; patching, monitoring and restore are the owner's responsibility. No sleeping on a paid VM. HTTPS needs a domain and TLS proxy/certificate. | Published Linux/Unix 4-GB, 2-vCPU, 80-GB bundle is **$24/month (~₹2,160)** before snapshots/domain; Mumbai bundles include half the listed transfer allowance. Lowest expected bill, highest operational burden. |

### Official pricing and capability references

- [Render pricing](https://render.com/pricing)
- [Render free-instance limits](https://render.com/docs/free)
- [Render Key Value and Valkey compatibility](https://render.com/docs/key-value)
- [Render Postgres extensions](https://render.com/docs/postgresql-extensions)
- [Render health checks](https://render.com/docs/health-checks)
- [Render Blueprint specification](https://render.com/docs/blueprint-spec)
- [Railway pricing and usage limits](https://railway.com/pricing)
- [Fly.io pricing](https://fly.io/docs/about/pricing/)
- [AWS Lightsail pricing, compute, transfer, storage snapshots](https://aws.amazon.com/lightsail/pricing/)
- [AWS Lightsail regions and availability zones](https://docs.aws.amazon.com/lightsail/latest/userguide/amazon-lightsail-regions-and-availability-zones.html)

## Recommended architecture

**Conditional recommendation: Render in Singapore**, with one continuously running Java 25 Docker web service, managed PostgreSQL 16 with PostGIS, and paid persistent Key Value. This is the least operationally demanding of the compared managed options and provides a stable HTTPS service URL without purchasing a domain. The app and data stores should share a region. The API and scheduled dispatch workers run in the same service; start with one instance because SSE subscribers are held in JVM memory.

Render's managed Key Value is Valkey 8, a Redis-compatible implementation based on Redis 7.2.4. Render documents it as a drop-in replacement for most Redis clients, but this project's GEO and Streams operations have not been tested against Valkey 8. If exact Redis 7.4 is mandatory, do not approve this design; the Lightsail Compose option can pin Redis 7.4 but has a single-host outage risk and requires Linux administration.

### Estimated cost

| Resource | Proposed size | Published monthly price |
|---|---|---:|
| API web service | 1 CPU / 2 GB (`1c-2g`) | $25.00 |
| PostgreSQL | 0.5 CPU / 1 GB (`0.5c-1g`) | $19.00 |
| Initial PostgreSQL storage | 1 GB | About $0.30 |
| Redis-compatible Key Value | 256 MB (`256mb`) | $10.00 |
| **Estimated baseline total** |  | **About $54.30/month** |

At an explicitly approximate exchange assumption of **₹90 per USD**, that is about **₹4,900/month**. Reserve roughly **$108.60 / ₹9,800 for two monthly billing periods** to cover the period through 31 January 2027. This is not a quote or a spend cap: taxes, bandwidth, storage growth, and usage beyond included allowances can increase it. Confirm the dashboard estimate and configure a spend alert before approving.

The lower-cost alternative is one AWS Lightsail Linux VM in Mumbai using Docker Compose: its published 4-GB / 2-vCPU / 80-GB SSD bundle is $24/month (about ₹2,160 at the same exchange assumption), plus snapshot storage at $0.05/GB-month and a domain if needed. Mumbai's bundled transfer allowance is half the standard listed amount. It can pin Java 25, PostGIS, and Redis 7.4, but the user would own OS patching, backup scheduling, Docker/Compose recovery, TLS renewal, and restore drills. A VM restart policy cannot recover from host/region failure; this option is cheaper but not the recommended beginner-managed route.

The Hobby workspace tier has no contractual uptime SLA. Paid service plans stay running and Render HTTP health checks can restart an unhealthy web service, but this does not guarantee uninterrupted availability through the requested date. The owner must keep billing active, monitor health, and avoid suspending or deleting resources.

## Prepared project configuration

The proposed [render.yaml](../render.yaml) is deliberately **not applied**. It specifies:

- Java 25 from the existing Dockerfile, with a 1 CPU / 2 GB web service.
- PostgreSQL 16, 1 GB initial disk, and the project's Flyway migration which enables PostGIS.
- Persistent 256 MB Key Value with `noeviction`; Render currently supplies Valkey 8.
- `/actuator/health` as the service health check and automatic health-based restarts.
- `autoDeployTrigger: "off"` to avoid an unapproved Git push automatically deploying.
- Generated `JWT_SECRET` and `PAYMENT_WEBHOOK_SECRET`; no committed credential values.
- `EVAL_ACTORS_ENABLED=false` by default.
- `.dockerignore` excludes local environment files, repository metadata, build output, and common private-key paths from the Docker build context.
- Dispatch workers enabled in the same application instance.

Paid Render Postgres includes point-in-time recovery. Hobby workspaces have a 3-day recovery window. Create periodic logical exports and test restoration; do not treat short-term recovery as an independent long-term backup.

### Security controls and remaining blockers before public evaluation

- `/api/eval/actors` requires a private `X-Eval-Secret`, remains disabled by default in production, and is rate-limited per resolved client IP. Production startup requires a distinct `EVAL_ACTORS_SECRET` (at least 32 bytes) if the endpoint is enabled.
- Rate-limit buckets are bounded to 10,000 keys and expire after inactivity. The limiter is process-local, so each application instance has independent limits; it is not a distributed quota.
- The filter trusts forwarded client addresses only when the immediate network peer matches an explicitly configured `TRUSTED_PROXY_CIDRS` entry, and then walks the forwarded chain from right to left. Keep the trust list empty unless the hosting proxy ranges are known and the proxy sanitizes/appends the chain.
- The webhook secret must be unique and stored in the provider secret manager. The published evaluation/test key is not for real payment notifications. No real payment integration is included in this demo deployment plan.
- Keep the optional AI API key unset unless the external provider, data handling, and privacy requirements are reviewed. The deterministic support fallback remains available.
- If an LLM key is configured, the outbound payload is minimized to order status, payment status, dispatch status, ETA method/minutes, and delay category. Addresses, exact coordinates, order ID, timeline messages, and raw tool outputs are not sent. Credentials, JWT-like strings, emails, phone numbers, and coordinate pairs in the customer question are redacted; exact-location questions use the local deterministic path. The provider flow remains unverified without a configured provider.
- Restrict CORS to the actual frontend origin if a browser client is deployed.
- Browser SSE uses `POST /api/orders/{id}/track-session` to set a short-lived HttpOnly order-scoped cookie; the JWT is not placed in the URL. The cookie uses `SameSite=Strict`, and the production profile enables `Secure`. Prefer a same-origin frontend/API arrangement (for example, reverse-proxy the API under the frontend origin); verify browser behavior through the actual hosting proxy.

## Required production environment

The Blueprint wires provider-managed Postgres and Key Value URLs to the app. Before a manual deployment, verify the resolved environment-variable names against [application-production.yml](../src/main/resources/application-production.yml) and `CloudServiceUrls`.

| Variable | Source / purpose |
|---|---|
| `SPRING_PROFILES_ACTIVE` | Must be `production` |
| `DATABASE_URL`, `DATABASE_USERNAME`, `DATABASE_PASSWORD` | Provider-managed PostgreSQL connection |
| `REDIS_URL` | Provider-managed Key Value connection; application maps supported `redis://` / `rediss://` URLs |
| `JWT_SECRET` | Unique generated secret; never print or commit it |
| `PAYMENT_WEBHOOK_SECRET` | Unique generated secret; use the payment provider's production secret only when a real integration is explicitly approved |
| `EVAL_ACTORS_ENABLED` | `false` unless the evaluator endpoint is explicitly required |
| `EVAL_ACTORS_SECRET` | Unique secret stored in the provider secret manager if evaluator actors are enabled |
| `TRUSTED_PROXY_CIDRS` | Empty by default; only the hosting edge's verified proxy CIDRs |
| `DISPATCH_WORKER_ENABLED` | `true` for the combined API/worker service |
| `CORS_ALLOWED_ORIGINS` | Exact approved frontend origin; leave unset if no browser frontend is connected |
| `AI_API_KEY` | Optional. Omit for deterministic fallback. |

Do not use a local development password or a production value from `.env.example`. The checked-in `.env.example` contains placeholders for local development only.

## Deployment and verification sequence (after approval)

1. Confirm the account, region, exact plans, database storage, Key Value version, spending alerts, and estimated tax/egress with the provider.
2. Obtain explicit approval for the listed resources and estimated recurring cost. Do not apply the Blueprint before that approval.
3. Ensure local Docker verification passes first, then deploy the selected branch manually with automatic deployment disabled.
4. Add generated secrets in the provider's secret manager; do not paste them into source, tickets, or chat.
5. Wait for `/actuator/health` to pass. Confirm the Flyway migration and PostGIS extension against the new database.
6. Check `/docs` and `/v3/api-docs`; test Redis GEO and stream consumer-group commands; verify dispatch, logs, database indexes, and data persistence.
7. Test SSE through the public proxy. The application uses a 30-minute emitter timeout but does not send periodic heartbeat events; proxy idle timeout and reconnect behavior are unresolved until measured.
8. Use isolated test accounts only. Do not run real payments or production load tests without a separately approved bounded test plan.
9. Record the actual HTTPS URL only after successful public probes. No URL is currently verified.

## Maintenance through 31 January 2027

- Keep the paid API, database, and Key Value plans active and payment method valid.
- Check `/actuator/health`, application logs, database storage, Redis availability, and monthly billing at least weekly.
- Export the database regularly and test restoring an export before the retention window expires.
- Rotate secrets through the provider dashboard, redeploy, and never print them.
- Keep actor provisioning disabled publicly unless required; if enabled, supply its private evaluation secret and verify evaluator client compatibility.
- Before 31 January 2027, decide whether to renew or deliberately shut down only after exporting data and obtaining approval for any deletion. Never delete storage as an unreviewed cleanup step.

## Approval required before any cloud action

The exact proposed resources are: a Render `1c-2g` public web service, a `0.5c-1g` PostgreSQL 16 database with PostGIS and 1 GB initial storage, and a persistent 256 MB Valkey 8 Key Value service, all in Singapore. The estimate is about **$54.30/month (₹4,900/month)**, with approximately **$108.60 (₹9,800)** for two billing periods before variable charges and taxes. There is no provider uptime SLA on this plan, and Valkey 8 is not exact Redis 7.4.

**No resources will be created until the user explicitly approves the provider, this resource list, and the resulting charges after checking the live provider quote.**
