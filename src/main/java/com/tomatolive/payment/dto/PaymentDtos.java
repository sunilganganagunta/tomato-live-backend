package com.tomatolive.payment.dto;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.UUID;

public final class PaymentDtos {

    private PaymentDtos() {}

    public record WebhookPayload(
            String id,
            String type,
            WebhookData data
    ) {}

    public record WebhookData(
            @JsonProperty("order_id") UUID orderId,
            BigDecimal amount
    ) {}

    public record WebhookAckResponse(
            boolean received,
            @JsonProperty("event_id") String eventId,
            String status,
            @JsonProperty("order_id") UUID orderId
    ) {}
}
