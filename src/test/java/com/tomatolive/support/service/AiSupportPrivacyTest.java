package com.tomatolive.support.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.support.domain.DelayCategory;
import com.tomatolive.support.dto.SupportDtos.DelayClassificationResult;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class AiSupportPrivacyTest {

    @Test
    void llmContextOnlyContainsMinimalNonLocationOrderFacts() throws Exception {
        Map<String, Object> status = Map.of(
                "status", "PICKED_UP",
                "payment_status", "PAID",
                "dispatched", true,
                "customer_email", "private@example.test");
        Map<String, Object> eta = Map.of(
                "eta_minutes", 8,
                "method", "haversine",
                "lat", 12.9716,
                "lng", 77.5946,
                "delivery_address", "Private address");
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("private_data", "stack trace or address");
        DelayClassificationResult delay = new DelayClassificationResult(
                DelayCategory.RIDER_TRAVEL_DELAY, 0.9, "Private internal detail", evidence);

        String context = new ObjectMapper().writeValueAsString(
                AiSupportService.toLlmSafeContext(status, eta, delay));

        assertThat(context).contains("PICKED_UP", "PAID", "eta_minutes", "RIDER_TRAVEL_DELAY");
        assertThat(context).doesNotContain("private@example.test", "12.9716", "77.5946",
                "Private address", "stack trace", "Private internal detail");
    }

    @Test
    void sensitiveCredentialsAndEmailAreRedactedFromForwardedQuestion() {
        String question = "My token=secret-value, email user@example.test and phone +1 (555) 123-4567; where is my order?";

        String redacted = AiSupportService.redactSensitiveQuestion(question);

        assertThat(redacted).doesNotContain("secret-value", "user@example.test", "555");
        assertThat(redacted).contains("[redacted credential]", "[redacted personal data]");
    }
}
