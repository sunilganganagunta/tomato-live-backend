package com.tomatolive.rider.service;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.repository.RiderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Automatically marks riders offline if no location ping has arrived within
 * RIDER_OFFLINE_THRESHOLD_SECONDS (default 60s), and removes them from Redis GEO.
 */
@Component
public class RiderOfflineSweepJob {

    private static final Logger log = LoggerFactory.getLogger(RiderOfflineSweepJob.class);

    private final RiderRepository riderRepository;
    private final RiderGeoService riderGeoService;
    private final RiderLocationService riderLocationService;
    private final TomatoLiveProperties properties;

    public RiderOfflineSweepJob(RiderRepository riderRepository,
                                RiderGeoService riderGeoService,
                                RiderLocationService riderLocationService,
                                TomatoLiveProperties properties) {
        this.riderRepository = riderRepository;
        this.riderGeoService = riderGeoService;
        this.riderLocationService = riderLocationService;
        this.properties = properties;
    }

    @Scheduled(fixedDelay = 10000)
    @Transactional
    public void sweepScheduledOfflineRiders() {
        if (!properties.getDispatch().isWorkerEnabled()) {
            return;
        }
        markOfflineRiders();
    }

    @Transactional
    public void markOfflineRiders() {
        Instant now = Instant.now();
        Instant cutoff = now.minusSeconds(properties.getDispatch().getRiderOfflineThresholdSeconds());

        List<RiderEntity> staleRiders = riderRepository.findAll().stream()
                .filter(RiderEntity::isOnline)
                .filter(r -> r.getLastSeenAt() == null || r.getLastSeenAt().isBefore(cutoff))
                .toList();

        if (!staleRiders.isEmpty()) {
            int updated = riderRepository.markStaleRidersOffline(cutoff, now);
            for (RiderEntity rider : staleRiders) {
                riderGeoService.removeRiderGeo(rider.getId());
                riderLocationService.evictRiderSyncState(rider.getId());
            }
            log.debug("Marked {} stale rider(s) offline", updated);
        }
    }
}
