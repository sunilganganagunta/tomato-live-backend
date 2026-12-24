package com.tomatolive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.service.DispatchEngineService;
import com.tomatolive.rider.service.RiderOfflineSweepJob;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TrackingAndSupportIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TomatoLiveProperties properties;

    @Autowired
    private DispatchEngineService dispatchEngineService;

    @Autowired
    private RiderOfflineSweepJob offlineSweepJob;

    @Test
    void fullLifecycleLocationOffersTrackingSseAndAiSupport() throws Exception {
        // 1. Provision actors
        HttpHeaders jsonHeaders = evalHeaders();
        ResponseEntity<JsonNode> actorsResp = restTemplate.postForEntity("/api/eval/actors",
                new HttpEntity<>(Map.of(
                        "riders", 1,
                        "restaurants", 1,
                        "customers", 2,
                        "near", Map.of("lat", 19.0760, "lng", 72.8777),
                        "rider_capacity", 2
                ), jsonHeaders), JsonNode.class);
        assertThat(actorsResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String riderId = actorsResp.getBody().get("riders").get(0).get("id").asText();
        String riderToken = actorsResp.getBody().get("riders").get(0).get("token").asText();
        String restId = actorsResp.getBody().get("restaurants").get(0).get("id").asText();
        String restToken = actorsResp.getBody().get("restaurants").get(0).get("token").asText();
        String custToken = actorsResp.getBody().get("customers").get(0).get("token").asText();
        String otherCustToken = actorsResp.getBody().get("customers").get(1).get("token").asText();
        UUID menuItemId = seedMenuItem(UUID.fromString(restId), "Dosa", new BigDecimal("250.00"));

        // 2. Rider sends location ping & rejects invalid/stale timestamps
        HttpHeaders rHeaders = authHeaders(riderToken);
        ResponseEntity<JsonNode> pingResp = restTemplate.postForEntity("/api/riders/" + riderId + "/location",
                new HttpEntity<>(Map.of("lat", 19.0765, "lng", 72.8780, "timestamp", Instant.now().toString()), rHeaders),
                JsonNode.class);
        assertThat(pingResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(pingResp.getBody().get("online").asBoolean()).isTrue();

        ResponseEntity<JsonNode> stalePing = restTemplate.postForEntity("/api/riders/" + riderId + "/location",
                new HttpEntity<>(Map.of("lat", 19.0765, "lng", 72.8780,
                        "timestamp", Instant.now().minusSeconds(60).toString()), rHeaders), JsonNode.class);
        assertThat(stalePing.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);

        // 3. Customer places order, payment webhook succeeds, restaurant accepts & marks READY
        HttpHeaders cHeaders = authHeaders(custToken);
        cHeaders.set("Idempotency-Key", "e2e-" + UUID.randomUUID());
        ResponseEntity<JsonNode> orderResp = restTemplate.postForEntity("/api/orders",
                new HttpEntity<>(Map.of(
                        "restaurant_id", restId,
                        "items", List.of(Map.of("menu_item_id", menuItemId, "quantity", 1)),
                        "delivery_lat", 19.0820,
                        "delivery_lng", 72.8850
                ), cHeaders), JsonNode.class);
        String orderId = orderResp.getBody().get("id").asText();

        // Pay
        long ts = Instant.now().getEpochSecond();
        String payBody = objectMapper.writeValueAsString(Map.of(
                "id", "evt_e2e_" + UUID.randomUUID(),
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", 250)
        ));
        HttpHeaders payHeaders = new HttpHeaders();
        payHeaders.setContentType(MediaType.APPLICATION_JSON);
        payHeaders.set("X-Signature", "t=" + ts + ",v1=" +
                HashUtils.hmacSha256Hex(properties.getPayment().getWebhookSecret(), ts + "." + payBody));
        assertThat(restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(payBody, payHeaders), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Restaurant ACCEPTED -> READY
        HttpHeaders restHeaders = authHeaders(restToken);
        assertThat(restTemplate.postForEntity("/api/orders/" + orderId + "/status",
                new HttpEntity<>(Map.of("status", "ACCEPTED"), restHeaders), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(restTemplate.postForEntity("/api/orders/" + orderId + "/status",
                new HttpEntity<>(Map.of("status", "READY"), restHeaders), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        // Trigger dispatch engine synchronously in test profile (worker-enabled=false)
        dispatchEngineService.processOrderDispatch(UUID.fromString(orderId));

        // 4. Test Hook 2: GET /api/riders/{id}/offers
        ResponseEntity<JsonNode> offersResp = restTemplate.exchange("/api/riders/" + riderId + "/offers",
                HttpMethod.GET, new HttpEntity<>(rHeaders), JsonNode.class);
        assertThat(offersResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(offersResp.getBody().get("offers").size()).isEqualTo(1);
        String offerId = offersResp.getBody().get("offers").get(0).get("offer_id").asText();

        // 5. Rider accepts offer & marks PICKED_UP
        assertThat(restTemplate.postForEntity("/api/riders/" + riderId + "/offers/" + offerId + "/accept",
                new HttpEntity<>(rHeaders), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(restTemplate.postForEntity("/api/orders/" + orderId + "/status",
                new HttpEntity<>(Map.of("status", "PICKED_UP"), rHeaders), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        // 6. AI Support answers grounded questions & blocks unauthorized customer
        ResponseEntity<JsonNode> aiResp = restTemplate.postForEntity("/api/support/ask",
                new HttpEntity<>(Map.of("order_id", orderId, "question", "Where is my order and what is the ETA?"),
                        authHeaders(custToken)), JsonNode.class);
        assertThat(aiResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(aiResp.getBody().get("order_status").asText()).isEqualTo("PICKED_UP");
        assertThat(aiResp.getBody().get("source").asText()).isEqualTo("deterministic_grounded");
        assertThat(aiResp.getBody().get("llm_used").asBoolean()).isFalse();
        assertThat(aiResp.getBody().get("tools_called").size()).isGreaterThanOrEqualTo(5);
        assertThat(aiResp.getBody().get("answer").asText()).contains("PICKED_UP");

        ResponseEntity<JsonNode> otherAiResp = restTemplate.postForEntity("/api/support/ask",
                new HttpEntity<>(Map.of("order_id", orderId, "question", "Where is my order?"),
                        authHeaders(otherCustToken)), JsonNode.class);
        assertThat(otherAiResp.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // 7. SSE Live Tracking rejects unauthorized customer & streams events to owner
        ResponseEntity<String> otherSse = restTemplate.exchange("/api/orders/" + orderId + "/track",
                HttpMethod.GET, new HttpEntity<>(authHeaders(otherCustToken)), String.class);
        assertThat(otherSse.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        ResponseEntity<String> queryTokenSse = restTemplate.getForEntity(
                "/api/orders/" + orderId + "/track?token=" + custToken, String.class);
        assertThat(queryTokenSse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<Void> otherSession = restTemplate.exchange(
                "/api/orders/" + orderId + "/track-session", HttpMethod.POST,
                new HttpEntity<>(authHeaders(otherCustToken)), Void.class);
        assertThat(otherSession.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        // Rider delivers order, releasing capacity
        assertThat(restTemplate.postForEntity("/api/orders/" + orderId + "/status",
                new HttpEntity<>(Map.of("status", "DELIVERED"), rHeaders), JsonNode.class).getStatusCode()).isEqualTo(HttpStatus.OK);

        // A short-lived HttpOnly cookie lets native browser EventSource authenticate without URL tokens.
        ResponseEntity<Void> session = restTemplate.exchange(
                "/api/orders/" + orderId + "/track-session", HttpMethod.POST,
                new HttpEntity<>(authHeaders(custToken)), Void.class);
        assertThat(session.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
        String setCookie = session.getHeaders().getFirst(HttpHeaders.SET_COOKIE);
        assertThat(setCookie).contains("TOMATO_TRACKING=").contains("HttpOnly")
                .contains("SameSite=Strict").contains("Path=/api/orders/" + orderId + "/track");
        String trackingCookie = setCookie.substring("TOMATO_TRACKING=".length(), setCookie.indexOf(';'));

        HttpHeaders cookieHeaders = new HttpHeaders();
        cookieHeaders.add(HttpHeaders.COOKIE, "TOMATO_TRACKING=" + trackingCookie);
        ResponseEntity<String> sseStream = restTemplate.exchange("/api/orders/" + orderId + "/track",
                HttpMethod.GET, new HttpEntity<>(cookieHeaders), String.class);
        assertThat(sseStream.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(sseStream.getBody()).contains("event:order_status");
        assertThat(sseStream.getBody()).contains("DELIVERED");
        assertThat(sseStream.getBody()).contains("event:eta_update");

        ResponseEntity<String> crossOrderSse = restTemplate.exchange(
                "/api/orders/" + UUID.randomUUID() + "/track", HttpMethod.GET,
                new HttpEntity<>(cookieHeaders), String.class);
        assertThat(crossOrderSse.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // Run offline sweep check cleanly
        offlineSweepJob.markOfflineRiders();
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(token);
        return headers;
    }
}
