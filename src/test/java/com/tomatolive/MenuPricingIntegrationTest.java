package com.tomatolive;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class MenuPricingIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void restaurantsAndMenusArePubliclyBrowseable() {
        Actor restaurant = register("RESTAURANT", "public-menu-owner");
        JsonNode menuItem = createMenuItem(restaurant, "Public item", new BigDecimal("5.00"), true);

        ResponseEntity<JsonNode> restaurants = restTemplate.getForEntity("/api/restaurants", JsonNode.class);
        ResponseEntity<JsonNode> menu = restTemplate.getForEntity(
                "/api/restaurants/" + restaurant.actorId() + "/menu", JsonNode.class);

        assertThat(restaurants.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(menu.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(menu.getBody().get(0).get("id").asText()).isEqualTo(menuItem.get("id").asText());
    }

    @Test
    void orderUsesServerMenuPriceAndRetainsPriceSnapshot() {
        Actor restaurant = register("RESTAURANT", "price-restaurant");
        Actor customer = register("CUSTOMER", "price-customer");
        JsonNode menuItem = createMenuItem(restaurant, "Masala Dosa", new BigDecimal("10.505"), true);

        HttpHeaders headers = authHeaders(customer.token());
        headers.set("Idempotency-Key", "price-" + UUID.randomUUID());
        ResponseEntity<JsonNode> created = restTemplate.postForEntity("/api/orders",
                new HttpEntity<>(Map.of(
                        "restaurant_id", restaurant.actorId(),
                        "items", List.of(Map.of(
                                "menu_item_id", menuItem.get("id").asText(),
                                "quantity", 2,
                                "unit_price", new BigDecimal("0.01"))),
                        "total", new BigDecimal("0.01"),
                        "delivery_lat", 12.9716,
                        "delivery_lng", 77.5946
                ), headers), JsonNode.class);

        assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        JsonNode order = created.getBody();
        assertThat(order.get("subtotal").decimalValue()).isEqualByComparingTo("21.02");
        assertThat(order.get("tax_amount").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(order.get("delivery_fee").decimalValue()).isEqualByComparingTo("0.00");
        assertThat(order.get("total").decimalValue()).isEqualByComparingTo("21.02");
        assertThat(order.get("items").get(0).get("unit_price").decimalValue())
                .isEqualByComparingTo("10.51");

        HttpHeaders restaurantHeaders = authHeaders(restaurant.token());
        ResponseEntity<JsonNode> updatedMenuItem = restTemplate.exchange(
                "/api/restaurants/" + restaurant.actorId() + "/menu/" + menuItem.get("id").asText(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "name", "Masala Dosa",
                        "description", "",
                        "price", new BigDecimal("20.00"),
                        "available", true
                ), restaurantHeaders),
                JsonNode.class);
        assertThat(updatedMenuItem.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<JsonNode> reread = restTemplate.exchange(
                "/api/orders/" + order.get("id").asText(),
                HttpMethod.GET,
                new HttpEntity<>(authHeaders(customer.token())),
                JsonNode.class);
        assertThat(reread.getBody().get("total").decimalValue()).isEqualByComparingTo("21.02");
        assertThat(reread.getBody().get("items").get(0).get("unit_price").decimalValue())
                .isEqualByComparingTo("10.51");
    }

    @Test
    void rejectsUnavailableAndForeignRestaurantItemsAndInvalidQuantities() {
        Actor restaurant = register("RESTAURANT", "menu-owner");
        Actor otherRestaurant = register("RESTAURANT", "other-menu-owner");
        Actor customer = register("CUSTOMER", "menu-customer");
        JsonNode foreignMenuItem = createMenuItem(otherRestaurant, "Foreign item", new BigDecimal("5.00"), true);

        ResponseEntity<JsonNode> foreignItemOrder = createOrder(
                customer, restaurant, foreignMenuItem.get("id").asText(), 1);
        assertThat(foreignItemOrder.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(foreignItemOrder.getBody().get("error").get("code").asText())
                .isEqualTo("INVALID_MENU_ITEMS");

        JsonNode ownMenuItem = createMenuItem(restaurant, "Unavailable item", new BigDecimal("5.00"), true);
        HttpHeaders ownerHeaders = authHeaders(restaurant.token());
        ResponseEntity<JsonNode> unavailable = restTemplate.exchange(
                "/api/restaurants/" + restaurant.actorId() + "/menu/" + ownMenuItem.get("id").asText(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "name", "Unavailable item",
                        "description", "",
                        "price", new BigDecimal("5.00"),
                        "available", false
                ), ownerHeaders),
                JsonNode.class);
        assertThat(unavailable.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<JsonNode> unavailableOrder = createOrder(
                customer, restaurant, ownMenuItem.get("id").asText(), 1);
        assertThat(unavailableOrder.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(unavailableOrder.getBody().get("error").get("code").asText())
                .isEqualTo("INVALID_MENU_ITEMS");

        HttpHeaders headers = authHeaders(customer.token());
        headers.set("Idempotency-Key", "quantity-" + UUID.randomUUID());
        ResponseEntity<JsonNode> invalidQuantity = restTemplate.postForEntity("/api/orders",
                new HttpEntity<>(Map.of(
                        "restaurant_id", restaurant.actorId(),
                        "items", List.of(Map.of(
                                "menu_item_id", ownMenuItem.get("id").asText(),
                                "quantity", 0)),
                        "delivery_lat", 12.9716,
                        "delivery_lng", 77.5946
                ), headers), JsonNode.class);
        assertThat(invalidQuantity.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void restaurantCannotModifyAnotherRestaurantsMenuAndInvalidPricesAreRejected() {
        Actor restaurant = register("RESTAURANT", "menu-owner-a");
        Actor otherRestaurant = register("RESTAURANT", "menu-owner-b");
        JsonNode menuItem = createMenuItem(restaurant, "Owned item", new BigDecimal("5.00"), true);

        ResponseEntity<JsonNode> forbidden = restTemplate.exchange(
                "/api/restaurants/" + restaurant.actorId() + "/menu/" + menuItem.get("id").asText(),
                HttpMethod.PUT,
                new HttpEntity<>(Map.of(
                        "name", "Tampered item",
                        "description", "",
                        "price", new BigDecimal("1.00"),
                        "available", true
                ), authHeaders(otherRestaurant.token())),
                JsonNode.class);
        assertThat(forbidden.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);

        HttpHeaders headers = authHeaders(restaurant.token());
        ResponseEntity<JsonNode> invalidPrice = restTemplate.postForEntity(
                "/api/restaurants/" + restaurant.actorId() + "/menu",
                new HttpEntity<>(Map.of(
                        "name", "Overflow",
                        "description", "",
                        "price", new BigDecimal("10000000000.00")
                ), headers),
                JsonNode.class);
        assertThat(invalidPrice.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    }

    private Actor register(String role, String prefix) {
        ResponseEntity<JsonNode> response = restTemplate.postForEntity("/api/auth/register",
                new HttpEntity<>(Map.of(
                        "email", prefix + "-" + UUID.randomUUID() + "@test.com",
                        "password", "secret123",
                        "name", prefix,
                        "role", role,
                        "lat", 12.9716,
                        "lng", 77.5946
                ), jsonHeaders()), JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return new Actor(response.getBody().get("actor_id").asText(), response.getBody().get("token").asText());
    }

    private JsonNode createMenuItem(Actor restaurant, String name, BigDecimal price, boolean available) {
        ResponseEntity<JsonNode> response = restTemplate.postForEntity(
                "/api/restaurants/" + restaurant.actorId() + "/menu",
                new HttpEntity<>(Map.of(
                        "name", name,
                        "description", "",
                        "price", price,
                        "available", available
                ), authHeaders(restaurant.token())),
                JsonNode.class);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        return response.getBody();
    }

    private ResponseEntity<JsonNode> createOrder(Actor customer, Actor restaurant, String menuItemId, int quantity) {
        HttpHeaders headers = authHeaders(customer.token());
        headers.set("Idempotency-Key", "menu-order-" + UUID.randomUUID());
        return restTemplate.postForEntity("/api/orders",
                new HttpEntity<>(Map.of(
                        "restaurant_id", restaurant.actorId(),
                        "items", List.of(Map.of("menu_item_id", menuItemId, "quantity", quantity)),
                        "delivery_lat", 12.9716,
                        "delivery_lng", 77.5946
                ), headers), JsonNode.class);
    }

    private HttpHeaders authHeaders(String token) {
        HttpHeaders headers = jsonHeaders();
        headers.setBearerAuth(token);
        return headers;
    }

    private HttpHeaders jsonHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return headers;
    }

    private record Actor(String actorId, String token) {}
}
