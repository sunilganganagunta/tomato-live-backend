# Tomato Live — API Documentation

- **Base URL:** `http://localhost:8080` for local Compose only. No public backend URL has been verified.
- **Swagger UI:** `/docs`
- **OpenAPI 3 JSON:** `/v3/api-docs`
- **Authentication:** Bearer JWT (`Authorization: Bearer <token>`) obtained from `/api/auth/register`, `/api/auth/login`, or `/api/eval/actors` (when enabled).
- **Verification note:** These are source-level API contracts. Docker, real database/Redis behavior, and public HTTP responses were not verified in the latest local audit.
- **Standard Error Format:**
```json
{
  "success": false,
  "error": {
    "code": "ERROR_CODE",
    "message": "Human-readable explanation"
  },
  "timestamp": "2026-12-21T12:00:00Z"
}
```

### Roles

| Role | Main access |
|---|---|
| `CUSTOMER` | Create orders; read and track owned orders; ask support about owned orders |
| `RESTAURANT` | Read its orders and perform restaurant-owned order transitions |
| `RIDER` | Update own location; list, accept, or reject own offers; progress assigned orders |
| `ADMIN` | Privileged operational and order access |

Public registration accepts `CUSTOMER`, `RESTAURANT`, or `RIDER`; it rejects `ADMIN`. The API does not expose a public admin-registration route.

---

## 1. Authentication

### `POST /api/auth/register` (Public)
Creates a `CUSTOMER`, `RESTAURANT`, or `RIDER` account (`ADMIN` self-registration is rejected with `403 ADMIN_REGISTRATION_FORBIDDEN`).
- **Request:**
```json
{
  "email": "customer@example.com",
  "password": "secret123",
  "name": "Aarav",
  "role": "CUSTOMER",
  "lat": 12.9716,
  "lng": 77.5946
}
```
- **Response (`201 Created`):** `{"token": "...", "user_id": "...", "actor_id": "...", "role": "CUSTOMER", "email": "..."}`
- The same route can register a restaurant or rider by changing `role`; keep any returned token private.

### `POST /api/auth/login` (Public, Rate Limited)
- **Request:** `{"email": "customer@example.com", "password": "secret123"}`
- **Response (`200 OK`):** Same `AuthResponse` structure with fresh JWT.
- Use `Authorization: Bearer <token>` on protected requests. Missing or invalid tokens return `401`.

---

## 2. Orders & State Machine

### Restaurant and Menu Browsing
- `GET /api/restaurants` and `GET /api/restaurants/{restaurantId}/menu` are public.
- A restaurant owner or `ADMIN` can create a menu item with `POST /api/restaurants/{restaurantId}/menu` and update it with `PUT /api/restaurants/{restaurantId}/menu/{itemId}`.
- **Create/update request:** `{"name":"Masala Dosa","description":"Example","price":125,"available":true}`. Prices are INR and normalized to two decimal places.

### `POST /api/orders` (Role: `CUSTOMER`, Required Header: `Idempotency-Key`)
- **Request:**
```json
{
  "restaurant_id": "uuid",
  "items": [{"menu_item_id": "menu-item-uuid", "quantity": 2}],
  "delivery_lat": 12.9800,
  "delivery_lng": 77.6000,
  "delivery_address": "Indiranagar, Bengaluru"
}
```
- The server loads the selected available menu item and calculates all prices. Client-supplied prices and totals are not accepted.
- **Response (`201 Created`):**
```json
{
  "id": "uuid",
  "status": "PLACED",
  "subtotal": 250,
  "tax_amount": 0,
  "delivery_fee": 0,
  "total": 250,
  "payment_status": "PENDING",
  "customer_id": "uuid",
  "restaurant_id": "uuid",
  "assigned_rider_id": null,
  "delivery_lat": 12.98,
  "delivery_lng": 77.6,
  "items": [...]
}
```
- **Idempotency:** Same customer + same `Idempotency-Key` + same payload returns original order; different payload returns `409 IDEMPOTENCY_CONFLICT`.
- **Headers:** `Authorization: Bearer <customer-token>`, `Idempotency-Key: demo-order-001`, `Content-Type: application/json`.

### `GET /api/orders/{id}` (Role: Owning `CUSTOMER`, Owning `RESTAURANT`, Assigned `RIDER`, or `ADMIN`)
Returns full order object (`200 OK`), `403 FORBIDDEN` for non-owners, `404 ORDER_NOT_FOUND` if missing.

### `GET /api/orders` (Paginated)
Supports `?page=0&size=20` for `CUSTOMER`, `RESTAURANT`, or `ADMIN`; results are scoped to the caller's customer or restaurant ID. Riders receive `403` and should use their offers endpoint.

### `POST /api/orders/{id}/status`
Transitions along `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` or `CANCELLED`.
- **Request:** `{"status": "READY", "reason": "optional cancellation reason"}`
- **Response:** Updated order representation (`200 OK`).
- **Rules:**
  - `ACCEPTED` requires `RESTAURANT` owner (or `ADMIN`) **and** `payment_status == PAID` (otherwise `409 PAYMENT_REQUIRED`).
  - `READY` requires `RESTAURANT` owner (or `ADMIN`), queues asynchronous dispatch, returns immediately.
  - `PICKED_UP` / `DELIVERED` require the assigned `RIDER` (or `ADMIN`). `DELIVERED` releases rider capacity.

---

## 3. Payments Webhook

### `POST /api/payments/webhook` (Header: `X-Signature: t=<unix_sec>,v1=<hex_hmac_sha256>`)
- **Signing Formula:** `HMAC-SHA256(PAYMENT_WEBHOOK_SECRET, "<t>.<exact_raw_body>")`
- **Request:**
```json
{
  "id": "payment_event_001",
  "type": "payment.succeeded",
  "data": {"order_id": "uuid", "amount": 250}
}
```
- **Responses:** `200 OK` (`PROCESSED` or `ALREADY_PROCESSED`), `400` (amount mismatch/invalid payload), `401` (missing/invalid/expired signature), `409` (same `id` replayed with different payload).
- **Success example:** `{"received":true,"event_id":"payment_event_001","status":"PROCESSED","order_id":"uuid"}`.
- **Important:** Configure a unique secret through the environment/secret manager. Never use a test key for real payment processing.

---

## 4. Riders & Dispatch Offers

### `POST /api/riders/{id}/location` (Role: `RIDER` owner or `ADMIN`)
- **Request:** `{"lat": 12.9745, "lng": 77.5970, "timestamp": "2026-12-21T12:00:00Z"}`
- **Behavior:** Updates Redis GEO (`tomatolive:riders:geo`), sets `online=true` and `last_seen_at`, rejects stale out-of-order timestamps (`409 STALE_LOCATION_UPDATE`), selectively records history.
- **Response (`200 OK`):** `{"rider_id":"uuid","lat":12.9745,"lng":77.597,"online":true,"last_seen_at":"2026-12-21T12:00:00Z"}`.

### `GET /api/riders/{id}/offers` (Role: `RIDER` owner or `ADMIN`)
- **Response (`200 OK`):**
```json
{
  "offers": [
    {"offer_id": "uuid", "order_id": "uuid", "expires_at": "...", "distance_km": 0.84}
  ]
}
```

### `POST /api/riders/{id}/offers/{offerId}/accept` (Role: `RIDER` owner or `ADMIN`)
Atomically locks offer, order, and rider rows, reserves capacity, and creates the unique active assignment. Returns `200 OK` or `409` (`OFFER_EXPIRED`, `ORDER_ALREADY_ASSIGNED`, `RIDER_CAPACITY_EXCEEDED`, `RIDER_OFFLINE`).
- No request body is required. A successful response includes `offer_id`, `order_id`, `rider_id`, `status`, and `assigned_at`.
- **Response example:** `{"offer_id":"uuid","order_id":"uuid","rider_id":"uuid","status":"ACCEPTED","assigned_at":"2026-12-21T12:00:00Z"}`.

### `POST /api/riders/{id}/offers/{offerId}/reject` (Role: `RIDER` owner or `ADMIN`)
Marks offer `REJECTED` and triggers immediate re-dispatch to next eligible rider.
- No request body is required.
- **Response:** `OfferActionResponse` with the offer/order/rider IDs, `REJECTED` status, and timestamp.

---

## 5. Live Tracking (SSE) & AI Support

### `GET /api/orders/{id}/track` (`text/event-stream`, Role: `CUSTOMER` owner or `ADMIN`)
Streams:
- `event: order_status` — `{"order_id": "...", "status": "PICKED_UP", "timestamp": "..."}`
- `event: rider_location` — `{"lat": 12.9745, "lng": 77.5970, "timestamp": "..."}`
- `event: eta_update` — `{"eta_minutes": 4, "method": "RIDER_TO_CUSTOMER", "timestamp": "..."}`

The server configures a 30-minute emitter timeout. It sends an initial snapshot and then events when relevant order/location changes occur; a periodic heartbeat is not implemented. Reverse-proxy idle timeout and reconnect behavior must be verified on the chosen host.

Browser `EventSource` cannot set an `Authorization` header. An authenticated customer or admin first calls `POST /api/orders/{id}/track-session` with its Bearer token. The API returns `204 No Content` and sets a short-lived `TOMATO_TRACKING` cookie with `HttpOnly`, an order-specific `Path`, `SameSite=Strict`, and `Cache-Control: no-store`; it is `Secure` under the production profile. The cookie contains a short-lived JWT restricted to that one order's tracking GET. The GET endpoint also continues to accept an ordinary Bearer JWT for clients such as `curl`. JWTs in query strings are ignored.

The browser must call the session endpoint and open `EventSource` on the same origin; the current cookie/CORS policy is not intended for third-party cross-site embedding. Tracking authorization still checks order ownership/admin role on the server.

### `POST /api/support/ask` (Role: `CUSTOMER` owner or `ADMIN`)
- **Request:** `{"order_id": "uuid", "question": "Where is my order and why is it late?"}`
- **Response (`200 OK`):** Includes `answer`, `source` (`llm_tool_grounded` or `deterministic_grounded`), `llm_used` (`boolean`), `model_used`, `tools_called`, `order_status`, `eta_minutes`, `delay_classification` (category + evidence), and `data`.
- No configured external LLM provider was tested in the latest validation; when no provider key is set, the implementation uses its deterministic fallback.

---

## 6. Evaluation & Operations

- `POST /api/eval/actors` (only active when `EVAL_ACTORS_ENABLED=true`): Requires `X-Eval-Secret`; returns `201 Created` with riders, restaurants, customers, JWTs, and Redis GEO coordinates. The request/response JSON shape is unchanged. Request limits are `riders: 0-500`, `restaurants: 0-200`, `customers: 0-500`, and `rider_capacity: 1-10`.
- The route is IP-rate-limited (initial burst of 10, then 1 request per 6 seconds). The in-memory bucket table has a fixed 10,000-client bound and expires idle keys. Configure `TRUSTED_PROXY_CIDRS` only with reverse proxies that sanitize/append forwarded address chains. The endpoint remains disabled by default in production; enabling it also requires a unique `EVAL_ACTORS_SECRET` of at least 32 bytes. Keep that value in a secret manager and do not send it from public browser code.
- **Response shape:** Arrays named `riders`, `restaurants`, and `customers`; each actor includes an `id` and `token`, and each rider also includes `capacity`. Treat tokens as credentials.
- `GET /api/ops/metrics` (Role: `ADMIN`): Returns active orders, ready orders, available online riders, demand ratio, and surge flag.
- **Response example:** `{"active_orders":1,"ready_orders":1,"available_online_riders":2,"demand_to_rider_ratio":0.5,"surge_active":false,"timestamp":"2026-12-21T12:00:00Z"}`.
- `GET /actuator/health`: Public health status. Detailed component output is restricted; internally it checks database, Redis, and dispatch worker health.
- `GET /docs`: Swagger UI; `GET /v3/api-docs`: OpenAPI 3 JSON.

### Evaluation actor request example (explicitly enabled evaluation environments only)

```http
POST /api/eval/actors
Content-Type: application/json
X-Eval-Secret: <evaluation-secret>

{"riders":2,"restaurants":1,"customers":1,"near":{"lat":12.9716,"lng":77.5946},"rider_capacity":2}
```

When enabled and the secret is accepted, the response contains actor IDs and bearer tokens for those test actors. Do not copy the secret or returned tokens into logs or screenshots. Do not use the payment webhook test secret for real payment notifications.

### Protected request example

```bash
curl -X POST http://localhost:8080/api/orders \
  -H "Authorization: Bearer <customer-token>" \
  -H "Idempotency-Key: demo-order-001" \
  -H "Content-Type: application/json" \
  -d '{"restaurant_id":"<restaurant-uuid>","items":[{"menu_item_id":"<menu-item-uuid>","quantity":1}],"delivery_lat":12.98,"delivery_lng":77.60}'
```

## 7. Common Errors

| HTTP | Example codes | Typical cause |
|---|---|---|
| `400` | validation error, `MISSING_IDEMPOTENCY_KEY`, `PAYMENT_AMOUNT_MISMATCH` | Invalid body, coordinates, or required header |
| `401` | invalid/expired JWT, `INVALID_WEBHOOK_SIGNATURE` | Missing/invalid bearer token or webhook signature |
| `403` | `FORBIDDEN`, `EVAL_DISABLED` | Caller lacks role/ownership or evaluation actors are disabled |
| `404` | `ORDER_NOT_FOUND`, `RESTAURANT_NOT_FOUND` | Resource does not exist |
| `409` | `IDEMPOTENCY_CONFLICT`, `OFFER_EXPIRED`, `RIDER_CAPACITY_EXCEEDED` | Duplicate key with changed payload or conflicting state |
| `429` | `RATE_LIMIT_EXCEEDED` | Request exceeded a configured rate limit |

Error responses use the standard JSON shape at the top of this document. Exact messages can vary by validation and state-machine condition.

The route list and schemas are also published by the application at `/v3/api-docs`. Because no live service is available, this document does not include captured public HTTP responses.
