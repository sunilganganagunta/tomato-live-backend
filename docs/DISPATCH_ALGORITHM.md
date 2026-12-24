# Tomato Live — Asynchronous Dispatch Algorithm

This document describes the inspected implementation and intended behavior. The latency target and failure-recovery paths below are not current measurements; Docker/PostgreSQL/Redis runtime tests were unavailable in the latest audit.

## 1. Design Goals
1. **Non-blocking HTTP:** Marking an order `READY` must return immediately (`< 50 ms`) without waiting for rider search or offer acceptance.
2. **Zero Double Assignments:** An order may never have two active riders, even under simultaneous acceptance clicks or duplicate queue events.
3. **Strict Rider Capacity:** A rider with capacity `C` may never exceed `C` active orders.
4. **Fair Fan-Out:** Concurrent `READY` orders must spread across available idle riders instead of piling onto one closest rider.
5. **Fault Tolerance:** Worker crashes or temporary Redis pauses must never drop a dispatch job.

## 2. Step-by-Step Execution

### Step A: Order Ready & Outbox Enqueue (`OrderService`)
1. `POST /api/orders/{id}/status` (`READY`) locks the `orders` row (`FOR UPDATE`).
2. `OrderStateMachine` verifies the transition `ACCEPTED -> READY` by the owning restaurant or `ADMIN`.
3. `OrderService` persists `status = READY` and upserts `dispatch_jobs (status = QUEUED)` in the same PostgreSQL transaction.
4. After commit (`@TransactionalEventListener(phase = AFTER_COMMIT)`), `DispatchQueuePublisher` executes `XADD tomatolive:dispatch:orders * orderId <id>`.

### Step B: Asynchronous Stream Worker (`DispatchStreamWorker`)
- `pollStream()` reads up to `50` messages every `50 ms` via consumer group `dispatch-workers`, calling `DispatchEngineService.processOrderDispatch(orderId)` and then `XACK`.
- `recoverAndRetryJobs()` runs every `1000 ms` to:
  1. Reclaim pending Redis Stream entries idle `>= 15s` (`XCLAIM`) from any crashed worker.
  2. Poll PostgreSQL `dispatch_jobs` (`QUEUED` or `EXHAUSTED`) using `FOR UPDATE SKIP LOCKED`, ensuring zero lost jobs even if Redis restarted or paused.

### Step C: Eligible Rider Selection & Pending-Offer Fan-Out (`DispatchEngineService`)
Inside a PostgreSQL transaction:
1. Lock `orders` and `dispatch_jobs` (`FOR UPDATE`).
2. Abort early if order is no longer `READY`, already has an active assignment, or already has a `PENDING` offer.
3. Query `RiderGeoService.findNearestRiders(restaurant.lat, restaurant.lng, searchRadiusKm)` from Redis GEO (`GEORADIUS ... ASC COUNT 250`), with automatic PostgreSQL fallback if Redis is empty/down.
4. Exclude riders who already `REJECTED`, `EXPIRED`, or were `SUPERSEDED` for this order.
5. Batch-fetch candidate `RiderEntity` rows and active `PENDING` offer counts (`countActivePendingOffersByRider`).
6. Filter each candidate:
   - `online == true` and `lastSeenAt >= now - 60s`
   - `(activeOrderCount + pendingOffers) < capacity` (prevents head-of-line flooding)
   - If `activeOrderCount > 0`, verify **Bonus 1 Batch Compatibility** (pickup within `2.0 km` and dropoff within `3.0 km` of the rider's active order).
7. Compute transparent score (`distanceKm + pendingOffers * 5.0 + activeOrderCount * loadWeight`, where `loadWeight` adjusts from `0.5` to `0.25` when **Bonus 2 Surge** ratio `>= 1.5` is active).
8. Insert `rider_offers (status = PENDING, expires_at = now + 30s)` and update `dispatch_jobs` to `OFFER_SENT`.

### Step D: Atomic Acceptance & Timeout Race (`OfferManagementService` + `OfferTimeoutWorker`)
- `OfferTimeoutWorker` sweeps expired `PENDING` offers every `1s` using `FOR UPDATE SKIP LOCKED`, marks them `EXPIRED`, sets `dispatch_jobs` back to `QUEUED`, and re-publishes to Redis Streams for the next rider.
- `OfferManagementService.acceptOffer` locks:
  1. `rider_offers` row (`FOR UPDATE`) — serializes directly with `OfferTimeoutWorker` and concurrent clicks. If expired, persists `EXPIRED` (`noRollbackFor = OfferExpiredException`), re-enqueues order, and throws `409 OFFER_EXPIRED`.
  2. `orders` row (`FOR UPDATE`) — verifies `READY` and unassigned.
  3. `riders` row (`FOR UPDATE`) — verifies online (`lastSeenAt >= now - 60s`) and runs atomic `UPDATE riders SET active_order_count = active_order_count + 1 WHERE id = :id AND active_order_count < capacity`.
  4. Inserts `rider_assignments (active = true)` guarded by `uq_active_assignment_per_order`.
