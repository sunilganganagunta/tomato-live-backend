package com.tomatolive;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvalActorsAuthorizationTest extends BaseIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void actorProvisioningRequiresConfiguredSecretAndKeepsResponseContract() {
        Map<String, Object> request = Map.of("riders", 0, "restaurants", 0, "customers", 1);
        HttpHeaders jsonHeaders = new HttpHeaders();
        jsonHeaders.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<JsonNode> missingSecret = restTemplate.postForEntity("/api/eval/actors",
                new HttpEntity<>(request, jsonHeaders), JsonNode.class);
        assertThat(missingSecret.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        HttpHeaders invalidHeaders = new HttpHeaders();
        invalidHeaders.setContentType(MediaType.APPLICATION_JSON);
        invalidHeaders.set("X-Eval-Secret", "incorrect");
        ResponseEntity<JsonNode> invalidSecret = restTemplate.postForEntity("/api/eval/actors",
                new HttpEntity<>(request, invalidHeaders), JsonNode.class);
        assertThat(invalidSecret.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);

        ResponseEntity<JsonNode> authorized = restTemplate.postForEntity("/api/eval/actors",
                new HttpEntity<>(request, evalHeaders()), JsonNode.class);
        assertThat(authorized.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        assertThat(authorized.getBody().get("riders")).isEmpty();
        assertThat(authorized.getBody().get("restaurants")).isEmpty();
        assertThat(authorized.getBody().get("customers")).hasSize(1);
        assertThat(authorized.getBody().get("customers").get(0).hasNonNull("id")).isTrue();
        assertThat(authorized.getBody().get("customers").get(0).hasNonNull("token")).isTrue();
    }
}
