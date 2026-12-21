package com.tomatolive.rider.service;

import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.domain.RiderLocationEntity;
import com.tomatolive.rider.dto.RiderDtos.LocationUpdateRequest;
import com.tomatolive.rider.dto.RiderDtos.LocationUpdateResponse;
import com.tomatolive.rider.dto.RiderDtos.RiderLocationUpdatedEvent;
import com.tomatolive.rider.repository.RiderLocationRepository;
import com.tomatolive.rider.repository.RiderRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class RiderLocationService {

    private static final Duration HISTORY_PERSIST_INTERVAL = Duration.ofSeconds(60);
    private static final double HISTORY_MIN_MOVE_KM = 0.25;

    private final RiderRepository riderRepository;
    private final RiderLocationRepository riderLocationRepository;
    private final RiderGeoService riderGeoService;
    private final ApplicationEventPublisher eventPublisher;

    public RiderLocationService(RiderRepository riderRepository,
                                RiderLocationRepository riderLocationRepository,
                                RiderGeoService riderGeoService,
                                ApplicationEventPublisher eventPublisher) {
        this.riderRepository = riderRepository;
        this.riderLocationRepository = riderLocationRepository;
        this.riderGeoService = riderGeoService;
        this.eventPublisher = eventPublisher;
    }

    @Transactional
    public LocationUpdateResponse updateLocation(UUID riderId,
                                                 LocationUpdateRequest request,
                                                 AuthenticatedUser caller) {
        if (caller.getRole() != RoleName.ADMIN &&
                !(caller.getRole() == RoleName.RIDER && caller.getActorId().equals(riderId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "You can only update location for your own rider profile.");
        }

        GeoUtils.validateCoordinates(request.lat(), request.lng());

        RiderEntity rider = riderRepository.findById(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND",
                        "Rider not found: " + riderId));

        Instant now = Instant.now();
        Instant pingTimestamp = request.timestamp() != null ? request.timestamp() : now;

        // Reject out-of-order / stale location updates
        if (pingTimestamp.isAfter(now.plusSeconds(30))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LOCATION_TIMESTAMP",
                    "Location timestamp cannot be significantly in the future.");
        }
        if (rider.getLastLocationTs() != null && pingTimestamp.isBefore(rider.getLastLocationTs())) {
            throw new ApiException(HttpStatus.CONFLICT, "STALE_LOCATION_UPDATE",
                    "Out-of-order location ping ignored because a newer timestamp has already been recorded.");
        }

        // 1. Update Redis GEO immediately for O(log N) lookup and 5-second ping throughput
        riderGeoService.updateRiderGeo(riderId, request.lat(), request.lng(), now);

        // 2. Update current state on rider row
        rider.setOnline(true);
        rider.setLastSeenAt(now);
        rider.setLastLocationTs(pingTimestamp);
        rider.setCurrentLat(request.lat());
        rider.setCurrentLng(request.lng());
        riderRepository.save(rider);

        // 3. Selectively persist historical breadcrumbs (avoid writing every 5s ping row)
        persistHistorySelectively(riderId, request.lat(), request.lng(), now);

        // 4. Notify live tracking SSE subscribers & recalculate ETA
        eventPublisher.publishEvent(new RiderLocationUpdatedEvent(riderId, request.lat(), request.lng(), now));

        return new LocationUpdateResponse(riderId, request.lat(), request.lng(), true, now);
    }

    private void persistHistorySelectively(UUID riderId, double lat, double lng, Instant now) {
        var lastOpt = riderLocationRepository.findTopByRiderIdOrderByRecordedAtDesc(riderId);
        if (lastOpt.isEmpty()) {
            saveHistory(riderId, lat, lng, now);
            return;
        }
        RiderLocationEntity last = lastOpt.get();
        Duration elapsed = Duration.between(last.getRecordedAt(), now);
        double movedKm = GeoUtils.haversineKm(last.getLat(), last.getLng(), lat, lng);
        if (elapsed.compareTo(HISTORY_PERSIST_INTERVAL) >= 0 || movedKm >= HISTORY_MIN_MOVE_KM) {
            saveHistory(riderId, lat, lng, now);
        }
    }

    private void saveHistory(UUID riderId, double lat, double lng, Instant now) {
        RiderLocationEntity loc = new RiderLocationEntity();
        loc.setRiderId(riderId);
        loc.setLat(lat);
        loc.setLng(lng);
        loc.setRecordedAt(now);
        riderLocationRepository.save(loc);
    }
}
