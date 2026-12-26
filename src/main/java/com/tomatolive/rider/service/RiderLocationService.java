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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class RiderLocationService {

    private static final Duration HISTORY_PERSIST_INTERVAL = Duration.ofSeconds(60);
    private static final double HISTORY_MIN_MOVE_KM = 0.25;
    private static final Duration DB_SYNC_INTERVAL = Duration.ofSeconds(3);
    private static final double DB_SYNC_MIN_MOVE_KM = 0.1;
    private static final int MAX_HISTORY_CACHE_ENTRIES = 10_000;

    private final RiderRepository riderRepository;
    private final RiderLocationRepository riderLocationRepository;
    private final RiderGeoService riderGeoService;
    private final ApplicationEventPublisher eventPublisher;
    private final TransactionTemplate txTemplate;
    private final Map<UUID, HistorySnapshot> lastHistoryByRider = new ConcurrentHashMap<>();
    private final Map<UUID, DbSyncSnapshot> lastDbSyncByRider = new ConcurrentHashMap<>();

    public RiderLocationService(RiderRepository riderRepository,
                                RiderLocationRepository riderLocationRepository,
                                RiderGeoService riderGeoService,
                                ApplicationEventPublisher eventPublisher,
                                PlatformTransactionManager transactionManager) {
        this.riderRepository = riderRepository;
        this.riderLocationRepository = riderLocationRepository;
        this.riderGeoService = riderGeoService;
        this.eventPublisher = eventPublisher;
        this.txTemplate = new TransactionTemplate(transactionManager);
    }

    public LocationUpdateResponse updateLocation(UUID riderId,
                                                 LocationUpdateRequest request,
                                                 AuthenticatedUser caller) {
        if (caller.getRole() != RoleName.ADMIN &&
                !(caller.getRole() == RoleName.RIDER && caller.getActorId().equals(riderId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "You can only update location for your own rider profile.");
        }

        GeoUtils.validateCoordinates(request.lat(), request.lng());

        Instant now = Instant.now();
        Instant pingTimestamp = request.timestamp() != null ? request.timestamp() : now;

        // Reject out-of-order / future location updates before opening a DB connection
        if (pingTimestamp.isAfter(now.plusSeconds(30))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_LOCATION_TIMESTAMP",
                    "Location timestamp cannot be significantly in the future.");
        }

        DbSyncSnapshot lastSync = lastDbSyncByRider.get(riderId);
        boolean needsDbSync = request.timestamp() != null
                || lastSync == null
                || Duration.between(lastSync.syncedAt(), now).compareTo(DB_SYNC_INTERVAL) >= 0
                || GeoUtils.haversineKm(lastSync.lat(), lastSync.lng(), request.lat(), request.lng()) >= DB_SYNC_MIN_MOVE_KM;

        if (!needsDbSync) {
            if (pingTimestamp.isBefore(lastSync.lastLocationTs())) {
                throw new ApiException(HttpStatus.CONFLICT, "STALE_LOCATION_UPDATE",
                        "Out-of-order location ping ignored because a newer timestamp has already been recorded.");
            }
        } else {
            txTemplate.execute(status -> {
                int updated = riderRepository.updateRiderLocationIfFresh(
                        riderId, request.lat(), request.lng(), now, pingTimestamp);
                if (updated == 0) {
                    RiderEntity rider = riderRepository.findById(riderId)
                            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND",
                                    "Rider not found: " + riderId));
                    if (rider.getLastLocationTs() != null && pingTimestamp.isBefore(rider.getLastLocationTs())) {
                        throw new ApiException(HttpStatus.CONFLICT, "STALE_LOCATION_UPDATE",
                                "Out-of-order location ping ignored because a newer timestamp has already been recorded.");
                    }
                    throw new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND",
                            "Rider not found: " + riderId);
                }

                persistHistorySelectively(riderId, request.lat(), request.lng(), now);
                return Boolean.TRUE;
            });
            cacheDbSyncSnapshot(riderId, new DbSyncSnapshot(request.lat(), request.lng(), now, pingTimestamp));
        }

        // Always update Redis GEO, online TTL, and SSE subscribers outside Postgres transactions
        riderGeoService.updateRiderGeo(riderId, request.lat(), request.lng(), now);
        eventPublisher.publishEvent(new RiderLocationUpdatedEvent(riderId, request.lat(), request.lng(), now));

        return new LocationUpdateResponse(riderId, request.lat(), request.lng(), true, now);
    }

    private void persistHistorySelectively(UUID riderId, double lat, double lng, Instant now) {
        HistorySnapshot last = lastHistoryByRider.get(riderId);
        if (last == null) {
            var lastOpt = riderLocationRepository.findTopByRiderIdOrderByRecordedAtDesc(riderId);
            if (lastOpt.isEmpty()) {
                saveHistory(riderId, lat, lng, now);
                return;
            }
            RiderLocationEntity entity = lastOpt.get();
            last = new HistorySnapshot(entity.getLat(), entity.getLng(), entity.getRecordedAt());
            cacheHistorySnapshot(riderId, last);
        }
        Duration elapsed = Duration.between(last.recordedAt(), now);
        double movedKm = GeoUtils.haversineKm(last.lat(), last.lng(), lat, lng);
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
        cacheHistorySnapshot(riderId, new HistorySnapshot(lat, lng, now));
    }

    public void evictRiderSyncState(UUID riderId) {
        lastDbSyncByRider.remove(riderId);
        lastHistoryByRider.remove(riderId);
    }

    private void cacheDbSyncSnapshot(UUID riderId, DbSyncSnapshot snapshot) {
        if (lastDbSyncByRider.size() >= MAX_HISTORY_CACHE_ENTRIES) {
            lastDbSyncByRider.clear();
        }
        lastDbSyncByRider.put(riderId, snapshot);
    }

    private void cacheHistorySnapshot(UUID riderId, HistorySnapshot snapshot) {
        if (lastHistoryByRider.size() >= MAX_HISTORY_CACHE_ENTRIES) {
            lastHistoryByRider.clear();
        }
        lastHistoryByRider.put(riderId, snapshot);
    }

    private record HistorySnapshot(double lat, double lng, Instant recordedAt) {}
    private record DbSyncSnapshot(double lat, double lng, Instant syncedAt, Instant lastLocationTs) {}
}
