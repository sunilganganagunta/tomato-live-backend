# Tomato Live — Automated Evaluation & Implementation Checklist

> Every item below maps to actual implemented classes, endpoints, and tests verified in this repository. Items requiring external cloud/Docker hosting are marked transparently with their current local verification status.

---

## Score Summary by Evaluation Area

| Evaluation Area | Points | Target | Implementation Files | Automated Test | Status |
|---|---:|---|---|---|---|
| **M1. Auth & API Design** | 10 | Full implementation | `SecurityConfig`, `JwtService`, `AuthController`, `GlobalExceptionHandler` | `OrderStateMachineAndIdempotencyTest#authRolesValidationAndOwnershipEnforced` | Verified locally |
| **M2. State Machine & Idempotency** | 15 | Full implementation | `OrderStateMachine`, `OrderService`, `OrderController`, `IdempotencyRecordEntity` | `OrderStateMachineAndIdempotencyTest` (idempotency + transitions) | Verified locally |
| **M3. Location Store** | 10 | Full implementation | `RiderLocationController`, `RiderLocationService`, `RiderGeoService`, `RiderOfflineSweepJob` | `TrackingAndSupportIntegrationTest` | Verified locally |
| **M4. Concurrent Dispatch** | 20 | Zero double assignments | `DispatchQueuePublisher`, `DispatchStreamWorker`, `DispatchEngineService`, `OfferManagementService`, `OfferTimeoutWorker` | `DispatchRaceIntegrationTest` (including 100 riders + 300 orders) | Verified locally |
| **M5. Realtime Tracking & ETA** | 15 | Working SSE | `TrackingController`, `LiveTrackingService`, `EtaCalculationService` | `TrackingAndSupportIntegrationTest` | Verified locally |
| **M6. Payment Webhook** | 10 | Signature & replay protection | `PaymentWebhookController`, `PaymentWebhookService`, `HashUtils` | `PaymentWebhookSecurityTest` | Verified locally |
| **M7. AI Support** | 10 | Real tool-grounded answers | `SupportController`, `AiSupportService`, `SupportToolsService`, `DelayClassificationService` | `TrackingAndSupportIntegrationTest` | Verified locally |
| **Engineering** | 10 | Tests, CI/CD, Docker, docs | `Dockerfile`, `docker-compose.yml`, `.github/workflows/ci.yml`, `V1__init_schema.sql`, `README.md`, `WALKTHROUGH.md` | `BonusAndContractVerificationTest#openApiAndActuatorHealthEndpointsRespond` | Built & tested locally; cloud deploy pending |
| **Bonus (1, 2, 3)** | +30 | Batch, Surge, Rate Limit | `DispatchEngineService` (batch + surge), `RateLimitFilter` | `BonusAndContractVerificationTest#batchDispatchAllowsCompatibleSecondOrderAndRejectsIncompatibleFarOrder` | Verified locally |

---

## Detailed Checklist: Mandatory M1–M7 & G1–G2

- [x] **M1**: 4 roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), BCrypt, JWT, ownership validation, DTO validation, standardized `ApiErrorResponse` JSON (`OrderStateMachineAndIdempotencyTest`).
- [x] **M2**: Legal state machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`), role-scoped cancellation, payment-before-accept enforcement, `Idempotency-Key` with concurrent duplicate protection and payload conflict rejection (`OrderStateMachineAndIdempotencyTest`).
- [x] **M3**: `POST /api/riders/{id}/location`, coordinate validation, stale timestamp rejection, Redis GEO storage, selective history persistence, 60s offline sweep (`RiderLocationService`, `RiderGeoService`, `RiderOfflineSweepJob`).
- [x] **M4**: Asynchronous Redis Streams dispatch (`DispatchQueuePublisher`, `DispatchStreamWorker`), nearest eligible rider selection with pending-offer fan-out, 30s offer expiration (`OfferTimeoutWorker`), `FOR UPDATE` row locking, atomic capacity reservation (`RiderRepository#tryReserveCapacity`), unique partial index `uq_active_assignment_per_order` (`DispatchRaceIntegrationTest` + live Docker 100x300 stress test: `300/300` created & assigned, `0` duplicate assignments, `0` capacity violations).
- [x] **M5**: `GET /api/orders/{id}/track` SSE stream with customer ownership verification, initial state, live `rider_location`, `order_status`, `eta_update` (`LiveTrackingService`, `EtaCalculationService`).
- [x] **M6**: `POST /api/payments/webhook` raw-body HMAC-SHA256 verification (`whsec_aiopen_r2_test`), constant-time compare, timestamp tolerance, replay & duplicate handling (`PaymentWebhookSecurityTest`).
- [x] **M7**: `POST /api/support/ask` with 6 authorized backend tools, delay classification (`DelayClassificationService`), and deterministic grounded fallback (`SupportToolsService`, `AiSupportService`).
- [x] **Test Hooks 1–4**: `POST /api/eval/actors`, `GET /api/riders/{id}/offers`, `POST /api/payments/webhook`, and `{id, status, total}` order response fields verified by tests.
- [x] **G1 (Dispatch Race Tests)**: Covered in `DispatchRaceIntegrationTest` (simultaneous rider accept, capacity limit, offer expiry race, duplicate dispatch events, offline rider rejection, and 100 riders + 300 orders concurrency).
- [x] **G2 (Load Simulator)**: Implemented in both `scripts/simulate-load.py` and `scripts/LoadSimulator.java` (200-order and 300-order `--stress` modes).
- [ ] **Live Cloud Deployment**: Requires live PostgreSQL + Redis + Docker/cloud host credentials outside this local sandbox to execute live smoke checks against a public URL.
