package com.tomatolive.eval;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

import java.util.List;
import java.util.UUID;

public final class EvalActorsDtos {

    private EvalActorsDtos() {}

    public record NearPoint(Double lat, Double lng) {}

    public record EvalActorsRequest(
            @Min(0) @Max(500) Integer riders,
            @Min(0) @Max(200) Integer restaurants,
            @Min(0) @Max(500) Integer customers,
            NearPoint near,
            @JsonProperty("rider_capacity") @Min(1) @Max(10) Integer riderCapacity
    ) {}

    public record RiderActor(UUID id, String token, int capacity) {}
    public record RestaurantActor(UUID id, String token) {}
    public record CustomerActor(UUID id, String token) {}

    public record EvalActorsResponse(
            List<RiderActor> riders,
            List<RestaurantActor> restaurants,
            List<CustomerActor> customers
    ) {}
}
