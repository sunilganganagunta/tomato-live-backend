package com.tomatolive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.config.TomatoLiveProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.*;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

class OrderStateMachineAndIdempotencyTest extends BaseIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TomatoLiveProperties properties;

    @Test
    void authRolesValidationAndOwnershipEnforced() throws Exception {
        // 1. Admin self-registration rejected
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> adminReg = restTemplate.postForEntity("/api/auth/register",
                new HttpEntity<>(Map.of(
                        "email", "bad-admin@test.com",
                        "password", "password123",
                        "name", "Bad Admin",
                        "role", "ADMIN"
                ), headers), JsonNode.class);
        assertThat(adminReg.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(adminReg.getBody().get("success").asBoolean()).isFalse();
        assertThat(adminReg.getBody().get("error").get("code").asText()).isEqualTo("ADMIN_REGISTRATION_FORBIDDEN");

        // 2. Register customer1, customer2, restaurant
        JsonNode cust1 = register("c1-" + UUID.randomUUID() + "@test.com", "Customer One", RoleName.CUSTOMER, null, null);
        JsonNode cust2 = register("c2-" + UUID.randomUUID() + "@test.com", "Customer Two", RoleName.CUSTOMER, null, null);
        JsonNode rest = register("r1-" + UUID.randomUUID() + "@test.com", "Pizza Place", RoleName.RESTAURANT, 12.9716, 77.5946);

        String c1Token = cust1.get("token").asText();
        String c2Token = cust2.get("token").asText();
        String restId = rest.get("actor_id").asText();
        UUID menuItemId = seedMenuItem(UUID.fromString(restId), "Biryani", new BigDecimal("250.00"));

        // 3. Unauthenticated request rejected with standard error format
        ResponseEntity<JsonNode> unauth = restTemplate.getForEntity("/api/orders/" + UUID.randomUUID(), JsonNode.class);
        assertThat(unauth.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(unauth.getBody().get("success").asBoolean()).isFalse();

        // 4. Customer 1 creates order
        ResponseEntity<JsonNode> created = createOrder(c1Token, restId, "idem-auth-1", menuItemId, 1);
        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        String orderId = created.getBody().get("id").asText();
        assertThat(created.getBody().get("status").asText()).isEqualTo("PLACED");
        assertThat(created.getBody().get("total").asInt()).isEqualTo(250);

        // 5. Customer 2 cannot read Customer 1's order
        HttpHeaders c2Headers = authHeaders(c2Token);
        ResponseEntity<JsonNode> forbiddenRead = restTemplate.exchange(
                "/api/orders/" + orderId, HttpMethod.GET, new HttpEntity<>(c2Headers), JsonNode.class);
        assertThat(forbiddenRead.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    @Test
    void idempotentOrderCreationAndConcurrentDuplicateProtection() throws Exception {
        JsonNode cust = register("idem-" + UUID.randomUUID() + "@test.com", "Idem Cust", RoleName.CUSTOMER, null, null);
        JsonNode rest = register("idem-r-" + UUID.randomUUID() + "@test.com", "Idem Rest", RoleName.RESTAURANT, 12.9716, 77.5946);
        String cToken = cust.get("token").asText();
        String restId = rest.get("actor_id").asText();
        UUID menuItemId = seedMenuItem(UUID.fromString(restId), "Biryani", new BigDecimal("250.00"));

        // Missing Idempotency-Key returns 400
        HttpHeaders noKeyHeaders = authHeaders(cToken);
        ResponseEntity<JsonNode> missingKey = restTemplate.postForEntity("/api/orders",
                new HttpEntity<>(orderPayload(restId, menuItemId, 1), noKeyHeaders), JsonNode.class);
        assertThat(missingKey.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // Concurrent duplicate POST /api/orders with same Idempotency-Key
        String key = "concurrent-key-" + UUID.randomUUID();
        ExecutorService pool = Executors.newFixedThreadPool(6);
        CountDownLatch ready = new CountDownLatch(6);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<ResponseEntity<JsonNode>>> futures = new ArrayList<>();

        for (int i = 0; i < 6; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                return createOrder(cToken, restId, key, menuItemId, 1);
            }));
        }
        ready.await();
        go.countDown();

        Set<String> returnedIds = new HashSet<>();
        for (Future<ResponseEntity<JsonNode>> f : futures) {
            ResponseEntity<JsonNode> resp = f.get(15, TimeUnit.SECONDS);
            assertThat(resp.getStatusCode().is2xxSuccessful()).isTrue();
            returnedIds.add(resp.getBody().get("id").asText());
        }
        pool.shutdown();
        assertThat(returnedIds).hasSize(1);

        // Reusing same key with different payload returns 409 CONFLICT
        ResponseEntity<JsonNode> mismatch = createOrder(cToken, restId, key, menuItemId, 2);
        assertThat(mismatch.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(mismatch.getBody().get("error").get("code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");
    }

    @Test
    void orderStateMachineEnforcesPaymentBeforeAcceptAndIllegalTransitions() throws Exception {
        JsonNode cust = register("sm-c-" + UUID.randomUUID() + "@test.com", "SM Cust", RoleName.CUSTOMER, null, null);
        JsonNode rest = register("sm-r-" + UUID.randomUUID() + "@test.com", "SM Rest", RoleName.RESTAURANT, 12.9716, 77.5946);
        String cToken = cust.get("token").asText();
        String rToken = rest.get("token").asText();
        String restId = rest.get("actor_id").asText();
        UUID menuItemId = seedMenuItem(UUID.fromString(restId), "Biryani", new BigDecimal("250.00"));

        ResponseEntity<JsonNode> created = createOrder(
                cToken, restId, "sm-" + UUID.randomUUID(), menuItemId, 1);
        String orderId = created.getBody().get("id").asText();

        // 1. Restaurant cannot accept before payment succeeds
        ResponseEntity<JsonNode> acceptBeforePay = updateStatus(rToken, orderId, "ACCEPTED");
        assertThat(acceptBeforePay.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
        assertThat(acceptBeforePay.getBody().get("error").get("code").asText()).isEqualTo("PAYMENT_REQUIRED");

        // 2. Process valid payment webhook
        sendSignedPaymentWebhook("evt_sm_" + UUID.randomUUID(), orderId, 250);

        // 3. Restaurant accepts -> READY
        assertThat(updateStatus(rToken, orderId, "ACCEPTED").getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(updateStatus(rToken, orderId, "READY").getStatusCode()).isEqualTo(HttpStatus.OK);

        // 4. Customer cannot cancel after READY
        ResponseEntity<JsonNode> lateCustCancel = updateStatus(cToken, orderId, "CANCELLED");
        assertThat(lateCustCancel.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 5. Cannot jump backward READY -> ACCEPTED
        ResponseEntity<JsonNode> backward = updateStatus(rToken, orderId, "ACCEPTED");
        assertThat(backward.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }

    private JsonNode register(String email, String name, RoleName role, Double lat, Double lng) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("email", email);
        body.put("password", "secret123");
        body.put("name", name);
        body.put("role", role.name());
        if (lat != null) body.put("lat", lat);
        if (lng != null) body.put("lng", lng);

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        ResponseEntity<JsonNode> resp = restTemplate.postForEntity("/api/auth/register", new HttpEntity<>(body, headers), JsonNode.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return resp.getBody();
    }

    private ResponseEntity<JsonNode> createOrder(String token, String restaurantId,
                                                  String idempotencyKey, UUID menuItemId, int quantity) {
        HttpHeaders headers = authHeaders(token);
        headers.set("Idempotency-Key", idempotencyKey);
        return restTemplate.postForEntity("/api/orders",
                new HttpEntity<>(orderPayload(restaurantId, menuItemId, quantity), headers), JsonNode.class);
    }

    private Map<String, Object> orderPayload(String restaurantId, UUID menuItemId, int quantity) {
        return Map.of(
                "restaurant_id", restaurantId,
                "items", List.of(Map.of("menu_item_id", menuItemId, "quantity", quantity)),
                "delivery_lat", 12.9750,
                "delivery_lng", 77.5990,
                "delivery_address", "Indiranagar, Bengaluru"
        );
    }

    private ResponseEntity<JsonNode> updateStatus(String token, String orderId, String status) {
        HttpHeaders headers = authHeaders(token);
        return restTemplate.postForEntity("/api/orders/" + orderId + "/status",
                new HttpEntity<>(Map.of("status", status), headers), JsonNode.class);
    }

    private void sendSignedPaymentWebhook(String eventId, String orderId, int amount) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "id", eventId,
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", amount)
        ));
        long ts = Instant.now().getEpochSecond();
        String sig = HashUtils.hmacSha256Hex(properties.getPayment().getWebhookSecret(), ts + "." + body);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("X-Signature", "t=" + ts + ",v1=" + sig);
        ResponseEntity<JsonNode> resp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(body, headers), JsonNode.class);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return headers;
    }
}
