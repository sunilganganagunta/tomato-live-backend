package com.tomatolive.order.dto;

import com.fasterxml.jackson.annotation.JsonAlias;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.JsonSerializer;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.domain.PaymentStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class OrderDtos {

    private OrderDtos() {}

    public static class CleanBigDecimalSerializer extends JsonSerializer<BigDecimal> {
        @Override
        public void serialize(BigDecimal value, JsonGenerator gen, SerializerProvider serializers) throws IOException {
            if (value == null) {
                gen.writeNull();
                return;
            }
            BigDecimal normalized = value.stripTrailingZeros();
            if (normalized.scale() < 0) {
                normalized = normalized.setScale(0);
            }
            gen.writeNumber(normalized);
        }
    }

    public record OrderItemRequest(
            @NotNull(message = "menu_item_id is required")
            @JsonProperty("menu_item_id")
            @JsonAlias("menuItemId")
            UUID menuItemId,

            @NotNull(message = "Quantity is required")
            @Min(value = 1, message = "Quantity must be at least 1")
            @Max(value = 100, message = "Quantity cannot exceed 100")
            Integer quantity
    ) {}

    public record CreateOrderRequest(
            @NotNull(message = "restaurant_id is required")
            @JsonProperty("restaurant_id")
            @JsonAlias("restaurantId")
            UUID restaurantId,

            @NotEmpty(message = "At least one menu item is required")
            @Size(max = 50, message = "An order cannot contain more than 50 menu item lines")
            @Valid
            List<OrderItemRequest> items,

            @NotNull(message = "delivery_lat is required")
            @JsonProperty("delivery_lat")
            @JsonAlias("deliveryLat")
            Double deliveryLat,

            @NotNull(message = "delivery_lng is required")
            @JsonProperty("delivery_lng")
            @JsonAlias("deliveryLng")
            Double deliveryLng,

            @JsonProperty("delivery_address")
            @JsonAlias("deliveryAddress")
            String deliveryAddress,

            @JsonProperty("estimated_prep_minutes")
            @Min(1) @Max(120)
            Integer estimatedPrepMinutes
    ) {}

    public record UpdateOrderStatusRequest(
            @NotNull(message = "status is required")
            OrderStatus status,
            String reason
    ) {}

    public record OrderItemResponse(
            UUID id,
            @JsonProperty("menu_item_id") UUID menuItemId,
            String name,
            int quantity,
            @JsonProperty("unit_price") @JsonSerialize(using = CleanBigDecimalSerializer.class) BigDecimal unitPrice,
            @JsonProperty("line_total") @JsonSerialize(using = CleanBigDecimalSerializer.class) BigDecimal lineTotal
    ) {}

    public record OrderResponse(
            UUID id,
            OrderStatus status,
            @JsonSerialize(using = CleanBigDecimalSerializer.class) BigDecimal subtotal,
            @JsonProperty("tax_amount")
            @JsonSerialize(using = CleanBigDecimalSerializer.class) BigDecimal taxAmount,
            @JsonProperty("delivery_fee")
            @JsonSerialize(using = CleanBigDecimalSerializer.class) BigDecimal deliveryFee,
            @JsonSerialize(using = CleanBigDecimalSerializer.class) BigDecimal total,
            @JsonProperty("payment_status") PaymentStatus paymentStatus,
            @JsonProperty("customer_id") UUID customerId,
            @JsonProperty("restaurant_id") UUID restaurantId,
            @JsonProperty("assigned_rider_id") UUID assignedRiderId,
            @JsonProperty("delivery_lat") double deliveryLat,
            @JsonProperty("delivery_lng") double deliveryLng,
            @JsonProperty("delivery_address") String deliveryAddress,
            List<OrderItemResponse> items,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("paid_at") Instant paidAt,
            @JsonProperty("accepted_at") Instant acceptedAt,
            @JsonProperty("ready_at") Instant readyAt,
            @JsonProperty("picked_up_at") Instant pickedUpAt,
            @JsonProperty("delivered_at") Instant deliveredAt,
            @JsonProperty("cancelled_at") Instant cancelledAt
    ) {}

    public record OrderReadyEvent(UUID orderId) {}

    public record OrderStatusChangedEvent(
            UUID orderId,
            OrderStatus previousStatus,
            OrderStatus newStatus,
            String message,
            Instant timestamp
    ) {}
}
