package com.tomatolive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.dispatch.service.DispatchEngineService;
import com.tomatolive.dispatch.service.OfferManagementService;
import com.tomatolive.eval.EvalActorsDtos;
import com.tomatolive.eval.EvalActorsService;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.domain.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.tomatolive.config.ProductionSecurityValidator;
import com.tomatolive.config.TomatoLiveProperties;
import org.springframework.mock.env.MockEnvironment;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class BonusAndContractVerificationTest extends BaseIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private EvalActorsService evalActorsService;

    @Autowired
    private DispatchEngineService dispatchEngineService;

    @Autowired
    private OfferManagementService offerManagementService;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private RiderOfferRepository riderOfferRepository;

    @Test
    void openApiAndActuatorHealthEndpointsRespond() throws Exception {
        ResponseEntity<String> openApi = restTemplate.getForEntity("/v3/api-docs", String.class);
        assertThat(openApi.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(openApi.getBody()).contains("/api/orders");
        assertThat(openApi.getBody()).contains("/api/payments/webhook");
        assertThat(openApi.getBody()).contains("/api/support/ask");

        JsonNode document = objectMapper.readTree(openApi.getBody());
        JsonNode paths = document.path("paths");
        assertThat(document.path("security").isMissingNode() || document.path("security").isEmpty()).isTrue();
        assertNoSecurity(paths.path("/api/auth/register").path("post"));
        assertNoSecurity(paths.path("/api/auth/login").path("post"));
        assertNoSecurity(paths.path("/api/payments/webhook").path("post"));
        assertNoSecurity(paths.path("/api/eval/actors").path("post"));

        String[][] bearerProtectedOperations = {
                {"/api/orders", "post"},
                {"/api/orders/{id}", "get"},
                {"/api/orders", "get"},
                {"/api/orders/{id}/status", "post"},
                {"/api/orders/{id}/track-session", "post"},
                {"/api/riders/{id}/location", "post"},
                {"/api/riders/{id}/offers", "get"},
                {"/api/riders/{id}/offers/{offerId}/accept", "post"},
                {"/api/riders/{id}/offers/{offerId}/reject", "post"},
                {"/api/support/ask", "post"},
                {"/api/ops/metrics", "get"},
                {"/api/ops/riders", "get"}
        };
        for (String[] endpoint : bearerProtectedOperations) {
            assertBearerSecurity(paths.path(endpoint[0]).path(endpoint[1]));
        }

        JsonNode trackingSecurity = paths.path("/api/orders/{id}/track").path("get").path("security");
        assertThat(hasStandaloneSecurity(trackingSecurity, "bearerAuth")).isTrue();
        assertThat(hasStandaloneSecurity(trackingSecurity, "trackingCookieAuth")).isTrue();
        assertThat(document.path("components").path("securitySchemes")
                .path("trackingCookieAuth").path("in").asText()).isEqualTo("cookie");

        assertRequiredHeader(paths.path("/api/payments/webhook").path("post"), "X-Signature");
        assertRequiredHeader(paths.path("/api/eval/actors").path("post"), "X-Eval-Secret");

        ResponseEntity<String> docs = restTemplate.getForEntity("/docs", String.class);
        // /docs redirects (302) or serves Swagger HTML (200)
        assertThat(docs.getStatusCode().is2xxSuccessful() || docs.getStatusCode().is3xxRedirection()).isTrue();

        ResponseEntity<String> health = restTemplate.getForEntity("/actuator/health", String.class);
        assertThat(health.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private void assertNoSecurity(JsonNode operation) {
        assertThat(operation.path("security").isMissingNode() || operation.path("security").isEmpty()).isTrue();
    }

    private void assertBearerSecurity(JsonNode operation) {
        JsonNode security = operation.path("security");
        assertThat(security.isArray()).isTrue();
        assertThat(security.size()).isEqualTo(1);
        assertThat(security.get(0).has("bearerAuth")).isTrue();
    }

    private boolean hasStandaloneSecurity(JsonNode security, String scheme) {
        for (JsonNode requirement : security) {
            if (requirement.size() == 1 && requirement.has(scheme)) {
                return true;
            }
        }
        return false;
    }

    private void assertRequiredHeader(JsonNode operation, String headerName) {
        JsonNode parameters = operation.path("parameters");
        for (JsonNode parameter : parameters) {
            if (headerName.equals(parameter.path("name").asText())) {
                assertThat(parameter.path("in").asText()).isEqualTo("header");
                assertThat(parameter.path("required").asBoolean()).isTrue();
                return;
            }
        }
        throw new AssertionError("Expected required header not documented: " + headerName);
    }

    @Test
    void productionSecurityValidatorRejectsPlaceholderSecretsAndAllowsGeneratedOnes() {
        MockEnvironment prodEnv = new MockEnvironment().withProperty("dummy", "1");
        prodEnv.setActiveProfiles("production");

        TomatoLiveProperties props = new TomatoLiveProperties();
        props.getSecurity().setJwtSecret("tomato-live-local-dev-secret-key-at-least-32-bytes-long-2026");
        props.getPayment().setWebhookSecret("whsec_aiopen_r2_test");
        props.getEval().setActorsEnabled(false);

        ProductionSecurityValidator validator = new ProductionSecurityValidator(prodEnv, props);
        assertThatThrownBy(validator::validateProductionSecrets)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("JWT_SECRET");

        props.getSecurity().setJwtSecret("a1b2c3d4e5f60718293a4b5c6d7e8f90a1b2c3d4e5f60718293a4b5c6d7e8f90");
        assertThatThrownBy(validator::validateProductionSecrets)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("PAYMENT_WEBHOOK_SECRET");

        props.getPayment().setWebhookSecret("whsec_9f8e7d6c5b4a392817263544556677889900aabbccddeeff");
        validator.validateProductionSecrets();

        props.getEval().setActorsEnabled(true);
        assertThatThrownBy(validator::validateProductionSecrets)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EVAL_ACTORS_SECRET");
        props.getEval().setActorsSecret("eval-secret-distinct-from-jwt-and-payment-webhook-secret");
        validator.validateProductionSecrets();

        props.getEval().setActorsSecret(props.getSecurity().getJwtSecret());
        assertThatThrownBy(validator::validateProductionSecrets)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EVAL_ACTORS_SECRET");

        props.getEval().setActorsSecret("eval-secret-distinct-from-jwt-and-payment-webhook-secret");
        props.getPayment().setWebhookSecret("whsec_aiopen_r2_test");
        validator.validateProductionSecrets();

        props.getEval().setActorsEnabled(false);
        assertThatThrownBy(validator::validateProductionSecrets)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("EVAL_ACTORS_ENABLED");
    }

    @Test
    void batchDispatchAllowsCompatibleSecondOrderAndRejectsIncompatibleFarOrder() {
        // Use isolated city coordinates (Chennai 13.0827, 80.2707)
        var actors = evalActorsService.generateActors(
                new EvalActorsDtos.EvalActorsRequest(1, 1, 2, new EvalActorsDtos.NearPoint(13.0827, 80.2707), 2));
        UUID riderId = actors.riders().get(0).id();
        UUID restId = actors.restaurants().get(0).id();
        UUID cust1 = actors.customers().get(0).id();
        UUID cust2 = actors.customers().get(1).id();

        // Order 1 near restaurant
        OrderEntity order1 = saveReadyOrder(cust1, restId, 13.0835, 80.2715);
        dispatchEngineService.processOrderDispatch(order1.getId());
        List<RiderOfferEntity> o1Offers = riderOfferRepository.findByOrderId(order1.getId());
        assertThat(o1Offers).hasSize(1);

        AuthenticatedUser riderUser = new AuthenticatedUser(UUID.randomUUID(), riderId, "r@test", "", RoleName.RIDER, true);
        offerManagementService.acceptOffer(riderId, o1Offers.get(0).getId(), riderUser);

        // Order 2 with dropoff very close to Order 1 (< 0.5 km) -> batch compatible!
        OrderEntity order2 = saveReadyOrder(cust2, restId, 13.0840, 80.2720);
        dispatchEngineService.processOrderDispatch(order2.getId());
        List<RiderOfferEntity> o2Offers = riderOfferRepository.findByOrderId(order2.getId());
        assertThat(o2Offers).hasSize(1);
        assertThat(o2Offers.get(0).getStatus()).isEqualTo(OfferStatus.PENDING);

        // Order 3 with dropoff ~8 km away -> NOT batch compatible while carrying order1!
        OrderEntity order3 = saveReadyOrder(cust2, restId, 13.1500, 80.3000);
        dispatchEngineService.processOrderDispatch(order3.getId());
        List<RiderOfferEntity> o3Offers = riderOfferRepository.findByOrderId(order3.getId());
        assertThat(o3Offers).isEmpty();

        // Rider assigned order listing returns only assigned orders; /api/ops/riders rejects non-admin
        String riderToken = actors.riders().get(0).token();
        org.springframework.http.HttpHeaders riderHeaders = new org.springframework.http.HttpHeaders();
        riderHeaders.setBearerAuth(riderToken);
        ResponseEntity<JsonNode> riderOrders = restTemplate.exchange(
                "/api/orders", org.springframework.http.HttpMethod.GET,
                new org.springframework.http.HttpEntity<>(riderHeaders), JsonNode.class);
        assertThat(riderOrders.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(riderOrders.getBody().get("content")).extracting(node -> node.get("id").asText())
                .contains(order1.getId().toString())
                .doesNotContain(order3.getId().toString());

        ResponseEntity<JsonNode> opsRidersForbidden = restTemplate.exchange(
                "/api/ops/riders", org.springframework.http.HttpMethod.GET,
                new org.springframework.http.HttpEntity<>(riderHeaders), JsonNode.class);
        assertThat(opsRidersForbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }

    private OrderEntity saveReadyOrder(UUID customerId, UUID restaurantId, double lat, double lng) {
        OrderEntity order = new OrderEntity();
        order.setId(UUID.randomUUID());
        order.setCustomerId(customerId);
        order.setRestaurantId(restaurantId);
        order.setStatus(OrderStatus.READY);
        order.setPaymentStatus(PaymentStatus.PAID);
        order.setTotal(BigDecimal.valueOf(250));
        order.setDeliveryLat(lat);
        order.setDeliveryLng(lng);
        order.setPaidAt(Instant.now());
        order.setAcceptedAt(Instant.now());
        order.setReadyAt(Instant.now());
        return orderRepository.save(order);
    }
}
