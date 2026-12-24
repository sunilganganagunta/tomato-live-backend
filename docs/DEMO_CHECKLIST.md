# Tomato Live - Demo Checklist

This checklist is a runbook, not evidence that the services have been tested. Do not claim a live demo succeeded until each step works in the actual environment.

## Before the demo

- [ ] Confirm Java 25 with `java -version` and `mvn -version`.
- [ ] Confirm Docker Desktop shows its Linux engine as running with `docker version`.
- [ ] Confirm `docker compose config --quiet` succeeds.
- [ ] Review the current Git branch and ensure `.env` and secret files are not tracked.
- [ ] Use local test data only. Do not display passwords, JWTs, webhook keys, or customer data on screen.
- [ ] If using a cloud service, confirm the public HTTPS URL and health endpoint immediately before presenting it.
- [ ] Keep evaluation actor creation disabled publicly unless required. If explicitly enabled, use a unique secret in `X-Eval-Secret`; never expose it in browser code or screenshots.

## Start the local demo safely

1. Start Docker Desktop and wait for the Linux engine.
2. From the project root, run `docker compose up --build`.
3. Wait for PostgreSQL and Redis health checks, then for the app to start and Flyway to finish.
4. Open `http://localhost:8080/actuator/health`, `http://localhost:8080/docs`, and `http://localhost:8080/v3/api-docs`.
5. If any step fails, show the error honestly. Do not describe a source-level or mocked test as a real database/Redis check.

Do not run `docker compose down -v`, `docker volume prune`, or any command that removes the existing `pgdata` or `redisdata` volumes. To stop the local stack after presenting, use `docker compose stop`.

## Suggested presentation sequence

### 1. Explain the architecture

- [ ] Show the modules in [ARCHITECTURE.md](../ARCHITECTURE.md).
- [ ] Explain: PostgreSQL is the source of truth; Redis is used for fast nearby lookup and queued work.
- [ ] State clearly whether the running backend is local or public.

### 2. Show API documentation and health

- [ ] Open `/docs` and `/v3/api-docs`.
- [ ] Open `/actuator/health`; describe only the components that the actual response shows.

### 3. Authenticate and create an order

- [ ] Register or log in as a test customer.
- [ ] Keep the token private; use it in the API client without showing its value.
- [ ] Create an order with an `Idempotency-Key`.
- [ ] Repeat the same request and key; expect the original result, not a second order.
- [ ] Reuse that key with a different payload; expect `409 IDEMPOTENCY_CONFLICT`.

### 4. Explain payment and state transitions

- [ ] Use only a local test webhook secret and fake order amount.
- [ ] Sign the exact request body with the test-only secret in a private local tool.
- [ ] Show that an invalid or expired signature is rejected, and that a duplicate event is idempotent.
- [ ] Explain `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`.
- [ ] Explain that restaurants cannot accept before payment is marked paid.
- [ ] Never send a real payment or use a test key with a real payment provider.

### 5. Show dispatch and capacity protection

- [ ] Submit a rider location update and show the actual response.
- [ ] Mark an eligible paid order ready.
- [ ] Show the actual pending offer and its expiry time.
- [ ] Accept an offer as its rider, then explain the row locks and capacity check.
- [ ] If demonstrating a race, run the focused integration test; do not make unsupported claims about production concurrency.

### 6. Show tracking and support

- [ ] For browser `EventSource`, request the short-lived order-scoped cookie from `/api/orders/{id}/track-session`; for `curl`, use the customer's Bearer token directly. Do not put a JWT in the URL.
- [ ] Update rider location and show events only if they actually arrive.
- [ ] Ask the support endpoint a question about the authorized test order.
- [ ] Identify `deterministic_grounded` versus `llm_tool_grounded` from the actual response.
- [ ] Do not claim external AI works unless a configured provider response was observed.

## Close and explain limits

- [ ] State that the current Java 25 suite has 28 passing tests and uses H2/mocked Redis.
- [ ] State whether real PostgreSQL, PostGIS, and Redis were exercised during this demo.
- [ ] State whether the public API is deployed and verified; currently no public URL is recorded.
- [ ] Stop local services with `docker compose stop`; do not remove volumes.
- [ ] Do not leave a load generator running.

## Evidence notes

The latest audit did not have access to the Docker Linux engine and no public deployment was available. Therefore the live health, Flyway runtime, Redis GEO/Streams, SSE, and public API steps above remain pending until run successfully.
