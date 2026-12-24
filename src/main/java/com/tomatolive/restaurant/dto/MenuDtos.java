package com.tomatolive.restaurant.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.tomatolive.order.dto.OrderDtos.CleanBigDecimalSerializer;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public final class MenuDtos {

    private MenuDtos() {}

    public record MenuItemRequest(
            @NotBlank @Size(max = 200) String name,
            @Size(max = 500) String description,
            @NotNull @DecimalMin("0.01") @Digits(integer = 10, fraction = 6) BigDecimal price,
            Boolean available
    ) {}

    public record MenuItemResponse(
            UUID id,
            @JsonProperty("restaurant_id") UUID restaurantId,
            String name,
            String description,
            @JsonSerialize(using = CleanBigDecimalSerializer.class) BigDecimal price,
            boolean available,
            @JsonProperty("created_at") Instant createdAt,
            @JsonProperty("updated_at") Instant updatedAt
    ) {}

    public record RestaurantResponse(
            UUID id,
            String name,
            String address,
            double lat,
            double lng,
            @JsonProperty("is_open") boolean open
    ) {}
}
