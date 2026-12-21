# Tomato Live — API Documentation

- **Swagger UI:** `/docs`
- **OpenAPI 3 JSON:** `/v3/api-docs`
- **Authentication:** Bearer JWT (`Authorization: Bearer <token>`) obtained from `/api/auth/register`, `/api/auth/login`, or `/api/eval/actors` (when enabled).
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

### `POST /api/auth/login` (Public, Rate Limited)
- **Request:** `{"email": "customer@example.com", "password": "secret123"}`
- **Response (`200 OK`):** Same `AuthResponse` structure with fresh JWT.

---

## 2. Orders & State Machine

### `POST /api/orders` (Role: `CUSTOMER`, Required Header: `Idempotency-Key`)
- **Request:**
```json
{
  "restaurant_id": "uuid",
  "items": [{"name": "Masala Dosa", "quantity": 2, "unit_price": 125}],
  "delivery_lat": 12.9800,
  "delivery_lng": 77.6000,
  "delivery_address": "Indiranagar, Bengaluru"
}
```
- **Response (`201 Created`):**
```json
{
  "id": "uuid",
  "status": "PLACED",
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

### `GET /api/orders/{id}` (Role: Owning `CUSTOMER`, Owning `RESTAURANT`, Assigned `RIDER`, or `ADMIN`)
Returns full order object (`200 OK`), `403 FORBIDDEN` for non-owners, `404 ORDER_NOT_FOUND` if missing.

### `GET /api/orders` (Paginated)
Supports `?page=0&size=20` for `CUSTOMER`, `RESTAURANT`, or `ADMIN`.

### `POST /api/orders/{id}/status`
Transitions along `PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED` or `CANCELLED`.
- **Request:** `{"status": "READY", "reason": "optional cancellation reason"}`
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

---

## 4. Riders & Dispatch Offers

### `POST /api/riders/{id}/location` (Role: `RIDER` owner or `ADMIN`)
- **Request:** `{"lat": 12.9745, "lng": 77.5970, "timestamp": "2026-12-21T12:00:00Z"}`
- **Behavior:** Updates Redis GEO (`tomatolive:riders:geo`), sets `online=true` and `last_seen_at`, rejects stale out-of-order timestamps (`409 STALE_LOCATION_UPDATE`), selectively records history.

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

### `POST /api/riders/{id}/offers/{offerId}/reject` (Role: `RIDER` owner or `ADMIN`)
Marks offer `REJECTED` and triggers immediate re-dispatch to next eligible rider.

---

## 5. Live Tracking (SSE) & AI Support

### `GET /api/orders/{id}/track` (`text/event-stream`, Role: `CUSTOMER` owner or `ADMIN`)
Streams:
- `event: order_status` — `{"order_id": "...", "status": "PICKED_UP", "timestamp": "..."}`
- `event: rider_location` — `{"lat": 12.9745, "lng": 77.5970, "timestamp": "..."}`
- `event: eta_update` — `{"eta_minutes": 4, "method": "RIDER_TO_CUSTOMER", "timestamp": "..."}`

### `POST /api/support/ask` (Role: `CUSTOMER` owner or `ADMIN`)
- **Request:** `{"order_id": "uuid", "question": "Where is my order and why is it late?"}`
- **Response (`200 OK`):** Includes `answer`, `source` (`llm_tool_grounded` or `deterministic_grounded`), `llm_used` (`boolean`), `model_used`, `tools_called`, `order_status`, `eta_minutes`, `delay_classification` (category + evidence), and `data`.

---

## 6. Evaluation & Operations

- `POST /api/eval/actors` (active only when `EVAL_ACTORS_ENABLED=true`): Provisions riders, restaurants, and customers with valid JWTs and Redis GEO coordinates.
- `GET /api/ops/metrics` (Role: `ADMIN`): Returns active orders, ready orders, available online riders, demand ratio, and surge flag.
- `GET /actuator/health`: Service & dependency health (`db`, `redis`, `dispatchWorker`).
