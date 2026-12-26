package com.tomatolive.rider.service;

import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.dto.RiderDtos.NearbyRiderCandidate;
import com.tomatolive.rider.repository.RiderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.geo.Circle;
import org.springframework.data.geo.Distance;
import org.springframework.data.geo.GeoResult;
import org.springframework.data.geo.GeoResults;
import org.springframework.data.geo.Metrics;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.connection.RedisGeoCommands;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/**
 * Manages live rider coordinates in Redis GEO (O(log N) updates & radius lookup),
 * with transparent PostgreSQL fallback if Redis is temporarily unreachable.
 */
@Service
public class RiderGeoService {

    private static final Logger log = LoggerFactory.getLogger(RiderGeoService.class);
    public static final String RIDER_GEO_KEY = "tomatolive:riders:geo";
    private static final String RIDER_SEEN_PREFIX = "tomatolive:rider:seen:";

    private final StringRedisTemplate redisTemplate;
    private final RiderRepository riderRepository;
    private final TomatoLiveProperties properties;

    public RiderGeoService(StringRedisTemplate redisTemplate,
                           RiderRepository riderRepository,
                           TomatoLiveProperties properties) {
        this.redisTemplate = redisTemplate;
        this.riderRepository = riderRepository;
        this.properties = properties;
    }

    public void updateRiderGeo(UUID riderId, double lat, double lng, Instant seenAt) {
        try {
            long ttlSec = Math.max(90L, properties.getDispatch().getRiderOfflineThresholdSeconds() + 30L);
            byte[] geoKeyBytes = RIDER_GEO_KEY.getBytes(StandardCharsets.UTF_8);
            byte[] memberBytes = riderId.toString().getBytes(StandardCharsets.UTF_8);
            byte[] seenKeyBytes = (RIDER_SEEN_PREFIX + riderId).getBytes(StandardCharsets.UTF_8);
            byte[] seenValBytes = String.valueOf(seenAt.toEpochMilli()).getBytes(StandardCharsets.UTF_8);
            Point point = new Point(lng, lat);

            // Pipeline GEOADD + SETEX into a single network round-trip
            redisTemplate.executePipelined((RedisCallback<Object>) connection -> {
                connection.geoCommands().geoAdd(geoKeyBytes, point, memberBytes);
                connection.stringCommands().setEx(seenKeyBytes, ttlSec, seenValBytes);
                return null;
            });
        } catch (Exception ex) {
            log.warn("Redis GEO update failed for rider {} (error type={})",
                    riderId, ex.getClass().getSimpleName());
        }
    }

    public void removeRiderGeo(UUID riderId) {
        try {
            redisTemplate.opsForGeo().remove(RIDER_GEO_KEY, riderId.toString());
            redisTemplate.delete(RIDER_SEEN_PREFIX + riderId);
        } catch (Exception ex) {
            log.warn("Redis GEO remove failed for rider {} (error type={})",
                    riderId, ex.getClass().getSimpleName());
        }
    }

    public Point getRiderCoordinates(UUID riderId) {
        try {
            List<Point> positions = redisTemplate.opsForGeo().position(RIDER_GEO_KEY, riderId.toString());
            if (positions != null && !positions.isEmpty() && positions.get(0) != null) {
                return positions.get(0);
            }
        } catch (Exception ex) {
            log.debug("Redis GEO position lookup failed for rider {} (error type={})",
                    riderId, ex.getClass().getSimpleName());
        }
        return riderRepository.findById(riderId)
                .filter(r -> r.getCurrentLat() != null && r.getCurrentLng() != null)
                .map(r -> new Point(r.getCurrentLng(), r.getCurrentLat()))
                .orElse(null);
    }

    public List<NearbyRiderCandidate> findNearestRiders(double centerLat, double centerLng, double radiusKm) {
        try {
            Circle circle = new Circle(new Point(centerLng, centerLat), new Distance(radiusKm, Metrics.KILOMETERS));
            RedisGeoCommands.GeoRadiusCommandArgs args = RedisGeoCommands.GeoRadiusCommandArgs
                    .newGeoRadiusArgs()
                    .includeDistance()
                    .sortAscending()
                    .limit(250);

            GeoResults<RedisGeoCommands.GeoLocation<String>> results =
                    redisTemplate.opsForGeo().radius(RIDER_GEO_KEY, circle, args);

            if (results != null && !results.getContent().isEmpty()) {
                List<NearbyRiderCandidate> candidates = new ArrayList<>();
                for (GeoResult<RedisGeoCommands.GeoLocation<String>> result : results.getContent()) {
                    try {
                        UUID riderId = UUID.fromString(result.getContent().getName());
                        double distKm = result.getDistance() != null ? result.getDistance().getValue() : 0.0;
                        candidates.add(new NearbyRiderCandidate(riderId, distKm));
                    } catch (IllegalArgumentException ignored) {
                    }
                }
                return candidates;
            }
        } catch (Exception ex) {
            log.warn("Redis GEO radius query failed, falling back to PostgreSQL (error type={})",
                    ex.getClass().getSimpleName());
        }

        // Database fallback when Redis is empty or unavailable
        Instant cutoff = Instant.now().minusSeconds(properties.getDispatch().getRiderOfflineThresholdSeconds());
        List<RiderEntity> onlineRiders = riderRepository.findEligibleOnlineRiders(cutoff);
        return onlineRiders.stream()
                .map(r -> new NearbyRiderCandidate(
                        r.getId(),
                        GeoUtils.haversineKm(centerLat, centerLng, r.getCurrentLat(), r.getCurrentLng())))
                .filter(c -> c.distanceKm() <= radiusKm)
                .sorted(Comparator.comparingDouble(NearbyRiderCandidate::distanceKm))
                .toList();
    }
}
