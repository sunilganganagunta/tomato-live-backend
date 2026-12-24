# Tomato Live — Automated Evaluation & Implementation Checklist

> This checklist separates source implementation and automated test coverage from real-service verification. The current JUnit suite uses H2 and mocked Redis; Docker, managed services, and public APIs were not verified in the latest audit.

---

## Score Summary by Evaluation Area

| Evaluation Area | Points | Target | Implementation Files | Automated Test | Status |
|---|---:|---|---|---|---|
| **M1. Auth & API Design** | 10 | Full implementation | `SecurityConfig`, `JwtService`, `AuthController`, `GlobalExceptionHandler` | `OrderStateMachineAndIdempotencyTest` | H2/API tests pass; no public test |
| **M2. State Machine & Idempotency** | 15 | Full implementation | `OrderStateMachine`, `OrderService`, `OrderController`, `IdempotencyRecordEntity` | `OrderStateMachineAndIdempotencyTest` | Test profile passes |
| **M3. Location Store** | 10 | Full implementation | `RiderLocationController`, `RiderLocationService`, `RiderGeoService`, `RiderOfflineSweepJob` | `TrackingAndSupportIntegrationTest` | Logic tested; real Redis GEO not verified |
| **M4. Concurrent Dispatch** | 20 | Prevent duplicate assignments | `DispatchQueuePublisher`, `DispatchStreamWorker`, `DispatchEngineService`, `OfferManagementService`, `OfferTimeoutWorker` | `DispatchRaceIntegrationTest` | H2 concurrency tests pass; real PostgreSQL/Redis load test not verified |
| **M5. Realtime Tracking & ETA** | 15 | SSE implementation | `TrackingController`, `LiveTrackingService`, `EtaCalculationService` | `TrackingAndSupportIntegrationTest` | Authorization/fallback tests; live SSE not verified |
| **M6. Payment Webhook** | 10 | Signature & replay protection | `PaymentWebhookController`, `PaymentWebhookService`, `HashUtils` | `PaymentWebhookSecurityTest` | H2-based tests pass; no real payment provider |
| **M7. AI Support** | 10 | Grounded tools and fallback | `SupportController`, `AiSupportService`, `SupportToolsService`, `DelayClassificationService` | `TrackingAndSupportIntegrationTest` | Deterministic path tested; external LLM not verified |
| **Engineering** | 10 | Tests, CI/CD, Docker, docs | `Dockerfile`, `docker-compose.yml`, `.github/workflows/ci.yml`, `V1__init_schema.sql`, docs | `BonusAndContractVerificationTest` | Maven checks pass; Docker engine unavailable |
| **Bonus (1, 2, 3)** | +30 | Batch, Surge, Rate Limit | `DispatchEngineService`, `RateLimitFilter` | `BonusAndContractVerificationTest`, rate-limit regression tests | Selected logic and bounded per-instance limiter tested |

---

## Detailed Checklist: Mandatory M1–M7 & G1–G2

- [x] **M1**: 4 roles (`CUSTOMER`, `RESTAURANT`, `RIDER`, `ADMIN`), BCrypt, JWT, ownership validation, DTO validation, standardized `ApiErrorResponse` JSON (`OrderStateMachineAndIdempotencyTest`).
- [x] **M2**: Legal state machine (`PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED`), role-scoped cancellation, payment-before-accept enforcement, `Idempotency-Key` with concurrent duplicate protection and payload conflict rejection (`OrderStateMachineAndIdempotencyTest`).
- [x] **M3 implementation**: `POST /api/riders/{id}/location`, coordinate validation, stale timestamp rejection, Redis GEO update, selective history persistence, and 60-second offline sweep. Real Redis behavior remains unverified.
- [x] **M4 implementation**: Redis Streams dispatch, nearest rider selection, 30-second offer expiry, row locking, atomic capacity reservation, and a unique active-assignment index. H2 concurrency tests pass; real Docker load results are not claimed.
- [x] **M5 implementation**: Authorized order-scoped SSE stream with initial state and event-driven location, status, and ETA updates. Live proxy behavior and heartbeats remain unverified.
- [x] **M6 implementation**: Raw-body HMAC-SHA256 verification, constant-time comparison, timestamp tolerance, and duplicate handling. Test-only secret values are not for real payments.
- [x] **M7 implementation**: Six authorized backend support tools, delay classification, and deterministic grounded fallback. External LLM provider behavior is not verified.
- [x] **Source test hooks**: The evaluation actor, rider offers, payment webhook, and order response contracts exist in source. Some application-path tests call the actor service, but no public evaluation endpoint was exercised; the route remains disabled in the proposed public configuration.
- [x] **G1 (Dispatch Race Tests)**: Test cases cover simultaneous acceptance, capacity, offer expiry, duplicate events, and offline rider rejection under the test profile. They do not prove real PostgreSQL/Redis behavior.
- [x] **G2 (Load Simulator)**: Simulator scripts exist in `scripts/simulate-load.py` and `scripts/LoadSimulator.java`; they were not run in this audit, so no load metrics are reported.
- [ ] **Live Cloud Deployment**: Requires live PostgreSQL + Redis + Docker/cloud host credentials outside this local sandbox to execute live smoke checks against a public URL.
- [x] **Evaluation actor endpoint hardening**: Requires `X-Eval-Secret`, has an IP-based rate limit with a bounded bucket store, and remains disabled by default in production. Evaluator/public-host compatibility still needs end-to-end testing.
