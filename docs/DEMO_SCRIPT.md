# Tomato Live - Demo Script

This script is for a future local or approved public demonstration. Older screenshots and test notes in the repository were not independently reproduced during the latest audit; do not present them as current runtime or performance evidence.

## 5-minute demo sequence

1. **Introduce the backend.** Show [ARCHITECTURE.md](../ARCHITECTURE.md) and explain the role of PostgreSQL, Redis GEO, and Redis Streams.
2. **Show the API contract.** Open `/docs` and `/v3/api-docs` only if a running service actually responds.
3. **Create an order.** Use a local test customer and `Idempotency-Key`; retry the same request and then try a changed payload with the same key.
4. **Show payment gating.** Use only a local test webhook secret and fake order data. Never use a test key with real payment processing.
5. **Show dispatch.** Mark a paid order `READY`, inspect the pending offer, and accept it as the assigned test rider.
6. **Show tracking and support.** Open the authorized SSE stream, update a test rider location, and ask support about that same test order.
7. **Close with evidence.** State the current verified test results and clearly separate them from any Docker, database, Redis, public API, or load test that has not been run.

## Important safety notes

- The evaluation actor endpoint is disabled by default in production. If explicitly enabled for a demonstration, it requires a private `X-Eval-Secret` and is IP-rate-limited; never expose its secret or returned JWTs.
- Browser `EventSource` uses `/api/orders/{id}/track-session` to set a short-lived HttpOnly cookie; do not put a JWT in the tracking URL.
- Do not show credentials, JWTs, webhook signatures, customer data, or `.env` values on screen.
- Do not run uncontrolled load against a public endpoint.
- Stop local services with `docker compose stop`; do not remove or prune named volumes.

For prerequisites and a fuller walkthrough, see [DEMO_CHECKLIST.md](DEMO_CHECKLIST.md) and [WALKTHROUGH.md](WALKTHROUGH.md).
