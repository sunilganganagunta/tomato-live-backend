package com.tomatolive.rider.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;

import java.time.Instant;
import java.util.UUID;

public final class RiderDtos {

    private RiderDtos() {}

    public record LocationUpdateRequest(
            @NotNull(message = "lat is required") Double lat,
            @NotNull(message = "lng is required") Double lng,
            Instant timestamp
    ) {}

    public record LocationUpdateResponse(
            @JsonProperty("rider_id") UUID riderId,
            double lat,
            double lng,
            boolean online,
            @JsonProperty("last_seen_at") Instant lastSeenAt
    ) {}

    public record RiderLocationUpdatedEvent(
            UUID riderId,
            double lat,
            double lng,
            Instant timestamp
    ) {}

    public record NearbyRiderCandidate(
            UUID riderId,
            double distanceKm
    ) {}
}
