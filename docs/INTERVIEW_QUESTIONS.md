# Tomato Live - 140 Interview Questions and Short Answers

Use these as learning prompts, not memorized claims. If a capability was not personally implemented, describe what the project does rather than claiming individual authorship. Performance and cloud behavior must be described only with verified evidence.

## A. 50 project and backend technical questions

1. **What problem does Tomato Live address?** It models reliable food-order progress, rider dispatch, live tracking, and customer support.
2. **Why is order idempotency important?** It prevents client retries from accidentally creating duplicate orders.
3. **How is an idempotency key scoped?** The database record is scoped to the customer and key, with a payload hash.
4. **What happens when the same key has a different payload?** The service rejects it with `409 IDEMPOTENCY_CONFLICT`.
5. **How is the order total handled?** The order service validates item input and computes/persists the amount using `BigDecimal`.
6. **What is an order state machine?** A rule set that allows only approved transitions such as `PLACED` to `ACCEPTED`.
7. **Why can a restaurant not accept an unpaid order?** The state machine checks the payment state before allowing acceptance.
8. **What does a database transaction provide?** Related writes succeed together or roll back together.
9. **Why publish dispatch after commit?** A worker should not receive a ready-order event before the database commit is visible.
10. **What is the dispatch outbox used for?** It keeps a durable database record that recovery workers can retry if Redis is unavailable.
11. **What is a partial unique index?** A unique constraint that applies only to rows matching a condition, such as active assignments.
12. **How does the app prevent two active riders for one order?** It combines row locks with a partial unique database index.
13. **How does the app enforce rider capacity?** A conditional database update reserves capacity only when the current count is below the limit.
14. **Why is Redis not the final authority for assignment?** Cache state can expire or be stale; database constraints protect durable business invariants.
15. **What is `FOR UPDATE`?** A row lock that serializes concurrent transactions changing the same record.
16. **What is `SKIP LOCKED` useful for?** A worker can process other eligible rows instead of waiting for rows another worker owns.
17. **What is Redis GEO used for?** Keeping current rider coordinates and retrieving nearby candidates efficiently.
18. **What does PostGIS add?** Spatial database types and functions; the migration enables the extension.
19. **How are offline riders detected?** A scheduled job marks riders stale after the configured 60-second threshold.
20. **Why selectively store GPS history?** It reduces frequent database writes while Redis retains the latest point.
21. **What does a Redis Stream consumer group provide?** Multiple workers can share messages with acknowledgement and pending-message tracking.
22. **What is a Pending Entries List?** Redis's list of delivered but not yet acknowledged stream messages.
23. **What is a dead-letter stream?** A place for work that exceeded its retry budget so it can be inspected later.
24. **What happens after an offer expires?** A scheduled worker expires it and re-enqueues the order for another rider.
25. **How is acceptance safe against timeout races?** Both paths lock the offer row and re-check its status and expiry.
26. **What does SSE provide?** Server-to-client updates over a long-lived HTTP response.
27. **What SSE events does the code emit?** Order status, rider location, and ETA updates.
28. **How is an SSE subscription authorized?** The tracking service checks order ownership or admin role before subscribing.
29. **How is ETA calculated?** It uses Haversine distance, configured average speed, prep time, and a surge adjustment.
30. **Is that ETA a road-route prediction?** No; it is a straight-line estimate, not live road-routing data.
31. **How does webhook HMAC work here?** The service signs/verifies the timestamp and exact raw request body with a shared secret.
32. **Why keep the raw body bytes?** Re-serializing JSON could change whitespace or key order and invalidate the signature.
33. **How are old webhook requests rejected?** The timestamp must fall within the configured tolerance window.
34. **How are duplicate webhook deliveries handled?** Event IDs and payload hashes are stored so the same event is not processed twice.
35. **What is a JWT?** A signed token carrying identity and authorization claims for API requests.
36. **What is role-based access control?** Permissions depend on roles such as customer, restaurant, rider, or admin.
37. **Why check ownership in service code?** A valid token alone must not grant access to another person's order.
38. **How are passwords stored?** The application uses BCrypt hashes rather than storing plain-text passwords.
39. **What is the standard API error shape?** A response includes a success flag, error code/message, and timestamp.
40. **What does the rate limiter currently cover?** Login, order creation, rider location, support, payment webhooks, and evaluator actor provisioning. Buckets are bounded and per application instance.
41. **How is evaluation actor creation protected?** It requires an `X-Eval-Secret`, is IP-rate-limited using trusted proxy configuration, and is disabled by default in production.
42. **How many actors can the evaluation request create?** Its field limits allow up to 500 riders, 200 restaurants, and 500 customers.
43. **How does AI support obtain order facts?** It calls backend tools that enforce the caller's access to the order.
44. **What happens when the AI API key is absent?** A deterministic backend-grounded answer is returned.
45. **Was an external LLM provider verified?** No external provider was configured or tested in the latest validation.
46. **What is Flyway's role?** It applies versioned database migrations during application startup.
47. **What does Hibernate schema validation do?** It checks entity mappings against the migrated schema instead of creating it.
48. **What do the current 19 tests prove?** Application behavior under the test profile; they use H2 and mocked Redis.
49. **Do those tests prove real PostGIS and Redis Streams?** No; those require a real service integration run.
50. **What is the verified performance result?** No load result is claimed in this audit; the Docker engine was unavailable.

## B. 20 Java and Spring Boot questions

1. **Why Java 25?** It is the selected LTS runtime and the project's configured compilation target.
2. **Where is the Java version set?** In `pom.xml`; Docker build and runtime stages also use Temurin 25.
3. **What is a Java record?** A concise immutable data carrier used for many API DTOs.
4. **What is dependency injection?** Spring creates and supplies collaborators instead of each class manually constructing them.
5. **Why constructor injection?** It makes required dependencies explicit and supports immutable fields and testing.
6. **What does `@Service` mean?** It marks a class as a Spring-managed business-logic component.
7. **What does `@Transactional` do?** It executes method database operations in a transaction boundary.
8. **What is propagation `REQUIRES_NEW` for?** It creates a separate transaction for a particular operation; the order path uses a new transaction around persistence.
9. **What is an event listener with `AFTER_COMMIT`?** It handles an event only after the current transaction commits successfully.
10. **What is `@Scheduled` used for?** It runs periodic jobs such as offer expiry and offline rider sweeps.
11. **What is `@RestControllerAdvice`?** Centralized handling that maps application exceptions to HTTP responses.
12. **How does Bean Validation work?** DTO constraints are checked when the request uses `@Valid`.
13. **What is Spring Security's filter chain?** Ordered request filters that authenticate and authorize HTTP traffic.
14. **Why use a stateless JWT API?** Requests carry signed identity rather than relying on a server-side web session.
15. **What does Spring Data JPA provide?** Repository abstractions for common persistence queries and entity operations.
16. **Why set `open-in-view` false?** It discourages lazy database queries during response serialization after a service operation ends.
17. **What does Actuator provide?** Operational endpoints such as application health and info.
18. **What is an `SseEmitter`?** Spring MVC's mechanism for writing server-sent events to a client response.
19. **What are virtual threads?** Lightweight Java threads that can simplify high-concurrency blocking tasks; they do not make every operation faster automatically.
20. **How do you validate a Java change?** Run focused tests first, then the Maven test/package commands under Java 25.

## C. 15 SQL and database questions

1. **Why PostgreSQL?** It provides transactions, constraints, row locking, indexing, and extensions needed by the project.
2. **What is PostGIS?** A PostgreSQL extension for spatial types and queries.
3. **What does Flyway migration `V1` do?** It enables PostGIS and creates the application's initial tables, indexes, and constraints.
4. **Why use a unique constraint for idempotency?** It handles concurrent requests that both pass an earlier application-level read.
5. **What is a foreign key?** A database rule that prevents references to missing related rows.
6. **What is a check constraint?** A database rule that rejects values outside an invariant, such as rider capacity bounds.
7. **What is a partial index?** An index covering only rows that match a `WHERE` condition.
8. **What is row-level locking?** Locking selected rows to coordinate concurrent updates without locking the whole table.
9. **Why use `FOR UPDATE SKIP LOCKED` for work queues?** Competing workers can claim different available rows without waiting on each other.
10. **What does ACID stand for?** Atomicity, consistency, isolation, and durability.
11. **Why use `BigDecimal` for money?** It avoids binary floating-point rounding in currency calculations.
12. **What does an index trade off?** Faster reads at the cost of storage and extra work on writes.
13. **Why paginate order listings?** To bound response size and avoid loading all records at once.
14. **What is connection pooling?** Reusing a bounded set of database connections rather than opening one for every request.
15. **Has the migration been tested on a live database in this audit?** No; the local Docker engine was unavailable.

## D. 15 Redis and distributed-systems questions

1. **Why Redis GEO?** It keeps current rider coordinates in a fast geospatial index.
2. **Why Redis Streams?** They provide a durable-ish message log with consumer groups and acknowledgements.
3. **What is `XADD`?** A Redis command that appends a record to a stream.
4. **What is `XREADGROUP`?** A command for consumer-group workers to read stream entries.
5. **What is `XACK`?** It records that a consumer has finished processing a stream message.
6. **What is `XCLAIM`?** It lets a worker take over an idle pending message under the configured recovery policy.
7. **Why keep a database outbox too?** It provides a durable retry record if stream publication or processing is interrupted.
8. **Can Redis alone guarantee one rider assignment?** No; relational locks and unique constraints enforce that invariant.
9. **What is at-least-once delivery?** A message can be retried, so handlers must tolerate duplicates.
10. **How does the project tolerate duplicate dispatch messages?** It checks order/offer state and uses a unique pending-offer constraint.
11. **What is cache invalidation?** Keeping cached data consistent with the system of record when values change or expire.
12. **What happens to GEO data if Redis restarts?** The latest points may need to be repopulated by rider updates; persistent business assignments stay in PostgreSQL.
13. **What is a race condition?** A result that depends on the timing of concurrent operations.
14. **Why is the proposed Render cache a compatibility question?** Render Key Value runs Valkey 8, not the exact local Redis 7.4 image.
15. **Were real Redis GEO and Streams commands verified in this run?** No; only mocked tests and source inspection were available.

## E. 15 DevOps and Docker questions

1. **Why use Docker?** It packages the app with a known runtime and makes environments more repeatable.
2. **Why is the Dockerfile multi-stage?** Maven/build tools stay in the builder image; the runtime image contains the JRE and app artifact.
3. **Which Java version does the Dockerfile use?** Temurin 25 for both the builder and runtime stages.
4. **Why run as a non-root user?** It reduces container privileges if the process is compromised.
5. **What does the health check do?** It requests `/actuator/health` and marks the container unhealthy when that request fails.
6. **What is Docker Compose for?** Defining the local API, PostgreSQL/PostGIS, Redis, dependencies, health checks, and named volumes together.
7. **Which Compose volumes hold data?** `pgdata` and `redisdata`.
8. **How do you preserve data while stopping?** Use `docker compose stop`; do not use `down -v` or prune volumes.
9. **What is CI?** Automated checks such as tests and packaging that run on code changes.
10. **What is a health check?** A probe that tells an orchestrator whether a service is ready or healthy.
11. **What does a restart policy do?** It asks the platform to restart a process after failure; it is not an uptime guarantee.
12. **Why bind the application to `PORT`?** Hosting platforms can assign the port dynamically.
13. **What is an environment secret manager?** A provider-controlled place to inject credentials without committing them to Git.
14. **What is the Docker status in this audit?** CLI and Compose are installed, but the Linux engine was unreachable; no image was built.
15. **What is required to continue local Docker checks?** Start Docker Desktop and, if Windows requires it, start its service from elevated PowerShell.

## F. 15 project architecture questions

1. **Why call it a modular monolith?** It is one deployable application with distinct packages and responsibilities.
2. **What is the source of truth?** PostgreSQL for durable orders, payments, and assignments.
3. **What data belongs in Redis?** Fast-changing rider positions and dispatch stream messages.
4. **What are the main modules?** Auth, actors, orders, payments, riders, dispatch, tracking, support, and operations.
5. **How does an order become dispatchable?** Restaurant marks it ready; a committed database job is published for a worker.
6. **How does dispatch select a rider?** It queries nearby GEO candidates and filters by online state, capacity, and current order/offer state.
7. **What does the offer expiry provide?** A retry path when a rider does not accept in time.
8. **How is capacity released?** Delivery or cancellation paths update assignments and rider capacity records.
9. **How does the support feature protect privacy?** Tool calls load data only after checking the caller's role and order ownership.
10. **What does the admin role do?** It has privileged access to approved operational and order functions.
11. **How does a client discover the API?** Swagger UI is at `/docs`; OpenAPI JSON is at `/v3/api-docs`.
12. **How would you split the monolith later?** Extract a module only after defining ownership, contracts, data boundaries, and measured need.
13. **What is a cloud deployment requirement?** Java 25 container support, persistent PostgreSQL/PostGIS, Redis-compatible GEO/Streams, secrets, and HTTPS.
14. **What is the proposed cloud caveat?** Render's managed Redis-compatible Key Value is Valkey 8, so it is not an exact Redis 7.4 match.
15. **Is there a live backend URL?** No verified public URL exists yet.

## G. 10 challenging failure and trade-off questions

1. **Redis becomes unavailable after order commit. What now?** The outbox job remains in PostgreSQL for recovery, but recovery must be verified against a real deployment.
2. **The worker processes a message twice. What prevents duplicates?** State checks, locking, unique constraints, and idempotent retry handling.
3. **Two riders accept simultaneously. What is the final authority?** PostgreSQL row locks and the unique active-assignment constraint.
4. **The rider is online in the database but stale in Redis. What is the risk?** Candidate filtering can be inconsistent; freshness checks and cleanup reduce the risk, but integration tests are needed.
5. **The service restarts during a request. What happens?** The transaction either commits or rolls back; a client retry should use the same idempotency key.
6. **The platform closes an idle SSE connection. What is missing?** Periodic heartbeats and a public proxy reconnect test; both need attention.
7. **The LLM invents an ETA. What should the client trust?** Structured backend ETA/status fields, not free-text model prose.
8. **The evaluation endpoint is abused. What is the current protection?** It requires a separate secret, has a bounded IP-based rate limiter, and stays disabled in production unless intentionally configured.
9. **The container passes tests but fails against PostGIS. Why?** H2 compatibility tests do not reproduce all PostgreSQL/PostGIS SQL and locking behavior.
10. **How would you discuss older stress figures?** Say they are not independently reproduced in this audit and make no current performance claim.
