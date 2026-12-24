package com.tomatolive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.config.TomatoLiveProperties;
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

class PaymentWebhookSecurityTest extends BaseIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TomatoLiveProperties properties;

    @Test
    void webhookVerifiesSignatureRejectsExpiredAndPreventsReplay() throws Exception {
        // Provision 1 restaurant and 1 customer via eval hook
        HttpHeaders headers = evalHeaders();
        ResponseEntity<JsonNode> actorsResp = restTemplate.postForEntity("/api/eval/actors",
                new HttpEntity<>(Map.of("riders", 0, "restaurants", 1, "customers", 1), headers), JsonNode.class);
        assertThat(actorsResp.getStatusCode()).isEqualTo(HttpStatus.CREATED);

        String custToken = actorsResp.getBody().get("customers").get(0).get("token").asText();
        String restId = actorsResp.getBody().get("restaurants").get(0).get("id").asText();
        UUID menuItemId = seedMenuItem(UUID.fromString(restId), "Pasta", new BigDecimal("250.00"));

        HttpHeaders orderHeaders = new HttpHeaders();
        orderHeaders.setContentType(MediaType.APPLICATION_JSON);
        orderHeaders.setBearerAuth(custToken);
        orderHeaders.set("Idempotency-Key", "pay-test-" + UUID.randomUUID());
        ResponseEntity<JsonNode> orderResp = restTemplate.postForEntity("/api/orders",
                new HttpEntity<>(Map.of(
                        "restaurant_id", restId,
                        "items", List.of(Map.of("menu_item_id", menuItemId, "quantity", 1)),
                        "delivery_lat", 12.9716,
                        "delivery_lng", 77.5946
                ), orderHeaders), JsonNode.class);
        String orderId = orderResp.getBody().get("id").asText();

        String eventId = "payment_event_" + UUID.randomUUID();
        String rawBody = objectMapper.writeValueAsString(Map.of(
                "id", eventId,
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", 250)
        ));

        // 1. Invalid signature -> 401
        long nowSec = Instant.now().getEpochSecond();
        HttpHeaders badSig = new HttpHeaders();
        badSig.setContentType(MediaType.APPLICATION_JSON);
        badSig.set("X-Signature", "t=" + nowSec + ",v1=deadbeef");
        ResponseEntity<JsonNode> badResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(rawBody, badSig), JsonNode.class);
        assertThat(badResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        // 2. Expired signature -> 401
        long oldSec = nowSec - 900;
        String oldSig = HashUtils.hmacSha256Hex(properties.getPayment().getWebhookSecret(), oldSec + "." + rawBody);
        HttpHeaders expiredSig = new HttpHeaders();
        expiredSig.setContentType(MediaType.APPLICATION_JSON);
        expiredSig.set("X-Signature", "t=" + oldSec + ",v1=" + oldSig);
        ResponseEntity<JsonNode> expiredResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(rawBody, expiredSig), JsonNode.class);
        assertThat(expiredResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(expiredResp.getBody().get("error").get("code").asText()).isEqualTo("EXPIRED_WEBHOOK_SIGNATURE");

        long underflowTimestamp = Long.MIN_VALUE;
        String underflowSignature = HashUtils.hmacSha256Hex(
                properties.getPayment().getWebhookSecret(), underflowTimestamp + "." + rawBody);
        HttpHeaders underflowHeaders = new HttpHeaders();
        underflowHeaders.setContentType(MediaType.APPLICATION_JSON);
        underflowHeaders.set("X-Signature", "t=" + underflowTimestamp + ",v1=" + underflowSignature);
        ResponseEntity<JsonNode> underflowResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(rawBody, underflowHeaders), JsonNode.class);
        assertThat(underflowResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(underflowResp.getBody().get("error").get("code").asText())
                .isEqualTo("EXPIRED_WEBHOOK_SIGNATURE");

        HttpHeaders overflowHeaders = new HttpHeaders();
        overflowHeaders.setContentType(MediaType.APPLICATION_JSON);
        overflowHeaders.set("X-Signature", "t=99999999999999999999,v1=" + "0".repeat(64));
        ResponseEntity<JsonNode> overflowResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(rawBody, overflowHeaders), JsonNode.class);
        assertThat(overflowResp.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(overflowResp.getBody().get("error").get("code").asText())
                .isEqualTo("INVALID_WEBHOOK_SIGNATURE");

        // 3. Wrong amount -> 400
        String wrongAmtBody = objectMapper.writeValueAsString(Map.of(
                "id", "wrong_amt_" + UUID.randomUUID(),
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", 999)
        ));
        String wrongAmtSig = HashUtils.hmacSha256Hex(properties.getPayment().getWebhookSecret(), nowSec + "." + wrongAmtBody);
        HttpHeaders wrongAmtHeaders = new HttpHeaders();
        wrongAmtHeaders.setContentType(MediaType.APPLICATION_JSON);
        wrongAmtHeaders.set("X-Signature", "t=" + nowSec + ",v1=" + wrongAmtSig);
        ResponseEntity<JsonNode> wrongAmtResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(wrongAmtBody, wrongAmtHeaders), JsonNode.class);
        assertThat(wrongAmtResp.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);

        // 4. Valid signature -> 200 PROCESSED
        String validSig = HashUtils.hmacSha256Hex(properties.getPayment().getWebhookSecret(), nowSec + "." + rawBody);
        String bodyWithDifferentWhitespace = rawBody.replace("{", "{ ");
        HttpHeaders rawBodyMismatchHeaders = new HttpHeaders();
        rawBodyMismatchHeaders.setContentType(MediaType.APPLICATION_JSON);
        rawBodyMismatchHeaders.set("X-Signature", "t=" + nowSec + ",v1=" + validSig);
        ResponseEntity<JsonNode> rawBodyMismatch = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(bodyWithDifferentWhitespace, rawBodyMismatchHeaders), JsonNode.class);
        assertThat(rawBodyMismatch.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders validHeaders = new HttpHeaders();
        validHeaders.setContentType(MediaType.APPLICATION_JSON);
        validHeaders.set("X-Signature", "t=" + nowSec + ",v1=" + validSig);
        ResponseEntity<JsonNode> okResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(rawBody, validHeaders), JsonNode.class);
        assertThat(okResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(okResp.getBody().get("status").asText()).isEqualTo("PROCESSED");

        // 5. Duplicate delivery of same event -> 200 ALREADY_PROCESSED (idempotent)
        ResponseEntity<JsonNode> dupResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(rawBody, validHeaders), JsonNode.class);
        assertThat(dupResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(dupResp.getBody().get("status").asText()).isEqualTo("ALREADY_PROCESSED");

        // 6. Replay event_id with tampered payload -> 409 CONFLICT
        String tamperedBody = objectMapper.writeValueAsString(Map.of(
                "id", eventId,
                "type", "payment.succeeded",
                "data", Map.of("order_id", orderId, "amount", 999)
        ));
        String tamperedSig = HashUtils.hmacSha256Hex(properties.getPayment().getWebhookSecret(), nowSec + "." + tamperedBody);
        HttpHeaders tamperedHeaders = new HttpHeaders();
        tamperedHeaders.setContentType(MediaType.APPLICATION_JSON);
        tamperedHeaders.set("X-Signature", "t=" + nowSec + ",v1=" + tamperedSig);
        ResponseEntity<JsonNode> replayResp = restTemplate.postForEntity("/api/payments/webhook",
                new HttpEntity<>(tamperedBody, tamperedHeaders), JsonNode.class);
        assertThat(replayResp.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
}
