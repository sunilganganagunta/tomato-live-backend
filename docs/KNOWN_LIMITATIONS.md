# Tomato Live - Known Limitations

This list distinguishes source-level behavior from infrastructure and deployment evidence. Last updated 22 December 2026.

## Runtime and infrastructure

- Java 25 clean tests and Maven packaging pass, but the tests use H2 in PostgreSQL compatibility mode and mocked Redis.
- Docker Desktop is not running and the Docker Linux engine is unavailable. The image has not been built; Compose services have not been started.
- PostgreSQL/PostGIS, Flyway against a real database, Redis GEO/Streams, and persistence across restarts are not verified at runtime.
- No public HTTPS backend URL exists. Public health, API, Swagger, authentication, and SSE requests have not been performed.
- No load test was run for the current source. Historical load figures are not current validation evidence.

## Security and external integrations

- Rate-limit buckets are bounded and expire, but they are in-memory and per application instance. Multiple instances do not share one quota.
- `X-Forwarded-For` is used only when the immediate network peer is in explicitly configured `TRUSTED_PROXY_CIDRS`. The hosting proxy CIDRs and header behavior must be confirmed before production configuration.
- Evaluator actor provisioning requires `X-Eval-Secret`, is disabled by default in production, and has an IP-based rate limit. Compatibility with an external evaluator has not been tested.
- Browser SSE relies on a short-lived HttpOnly cookie scoped to one order. The current cookie is `SameSite=Strict`, and production enables `Secure`; use a same-origin frontend/API arrangement and verify proxy behavior.
- SSE subscribers are held in one JVM and there is no periodic heartbeat. Multi-instance event fan-out and public proxy idle/reconnect behavior are not verified.
- Payment webhook validation uses raw-body HMAC and event idempotency in tests. No real payment provider is integrated; the test webhook key must never be used for real payment traffic.
- AI provider calls are optional and have not been tested with a real provider. The outbound context is minimized, and exact-location questions use the local deterministic path.

## Deployment and operations

- The prepared Render configuration is only a proposal; no paid resources, database, cache, domain, or deployment were created.
- Render Key Value currently runs Valkey 8 on new instances. It is Redis-compatible, but this project's GEO and Streams paths have not been smoke-tested against that service.
- The proposed starting deployment is a single API/worker instance. It has no provider SLA on the Hobby workspace tier; continued availability depends on paid resources remaining active and healthy.
- Backups, restoration, secret rotation, billing alerts, and the service's availability through 31 January 2027 remain operational tasks after approval.
- The external AI provider and real payment integration remain unavailable until separately configured and verified.

## Submission status

- The existing GitHub repository is public and was created after the required cutoff; see [HACKATHON_SUBMISSION.md](../HACKATHON_SUBMISSION.md).
- Current local changes are uncommitted and have not been pushed.
- There is no verified public live application link, so the complete hackathon submission is not yet ready.
