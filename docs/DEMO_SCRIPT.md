# Tomato Live — Live Demonstration & Screenshot Walkthrough Script

All screenshots in [docs/screenshots/](screenshots/) were captured directly from the running Docker Compose stack (`tomatolive-api` + PostgreSQL 16/PostGIS + Redis 7.4) and verified API responses.

1. **[01_architecture.png](screenshots/01_architecture.png) — Project Architecture:** Shows the modular monolith packages, ingress security filters, Redis GEO/Streams decoupling, and PostgreSQL ACID source of truth.
2. **[02_swagger_docs.png](screenshots/02_swagger_docs.png) — Swagger UI (`/docs`):** Live interactive OpenAPI 3 documentation served at `GET /docs`.
3. **[03_health_endpoint.png](screenshots/03_health_endpoint.png) — Actuator Health (`/actuator/health`):** Confirms PostgreSQL, Redis (`7.4.12`), and `dispatchWorker` (`PONG`) are all `UP`.
4. **[04_actor_creation.png](screenshots/04_actor_creation.png) — Actor Provisioning (`POST /api/eval/actors`):** Demonstrates generating test riders (with capacity), restaurants, and customers (tokens redacted).
5. **[05_order_creation.png](screenshots/05_order_creation.png) — Idempotent Order Creation (`POST /api/orders`):** Shows `{id, status: "PLACED", total: 250}` with `payment_status: "PENDING"`.
6. **[06_payment_webhook.png](screenshots/06_payment_webhook.png) — Signed Payment Webhook (`POST /api/payments/webhook`):** Confirms raw-body HMAC-SHA256 verification returning `PROCESSED`.
7. **[07_dispatch_offers.png](screenshots/07_dispatch_offers.png) — Asynchronous Dispatch Offers (`GET /api/riders/{id}/offers`):** Shows the Redis Stream worker creating exactly 1 `PENDING` offer even when duplicate events were injected.
8. **[08_rider_acceptance.png](screenshots/08_rider_acceptance.png) — Simultaneous Acceptance Race (`POST /api/riders/{id}/offers/{offerId}/accept`):** 6 concurrent accept attempts yield `[409, 200, 409, 409, 409, 409]` — exactly 1 winner.
9. **[09_sse_live_tracking.png](screenshots/09_sse_live_tracking.png) — Live SSE Tracking (`GET /api/orders/{id}/track`):** Streams `order_status`, `rider_location`, and dynamically recalculated `eta_update` events.
10. **[10_database_records.png](screenshots/10_database_records.png) — PostgreSQL + PostGIS Records:** Shows Flyway v1, PostGIS 3.4, 20 tables, and `DELIVERED` / `PAID` order rows.
11. **[11_redis_streams.png](screenshots/11_redis_streams.png) — Redis Streams Consumer Group:** `XINFO GROUPS tomatolive:dispatch:orders` confirming `dispatch-workers` has `pending: 0` and `lag: 0`.
12. **[12_stress_test_results.png](screenshots/12_stress_test_results.png) — Stress-Test & Recovery Summary:** Shows `100/100`, `200/100`, and `300/100` concurrent dispatch runs (`0` duplicate assignments, `0` capacity violations) plus worker-restart and Redis pause/unpause recovery.
