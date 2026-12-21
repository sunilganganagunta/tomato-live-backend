package com.tomatolive.dispatch.service;

import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.*;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.dto.RiderDtos.NearbyRiderCandidate;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderGeoService;
import com.tomatolive.tracking.domain.OrderTrackingEventEntity;
import com.tomatolive.tracking.repository.OrderTrackingEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Core asynchronous dispatch engine.
 * Ranks eligible online riders by distance (with optional batch compatibility and surge-aware scoring),
 * and creates a 30-second PENDING offer in PostgreSQL.
 */
@Service
public class DispatchEngineService {

    private static final Logger log = LoggerFactory.getLogger(DispatchEngineService.class);

    private final OrderRepository orderRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final RiderGeoService riderGeoService;
    private final DispatchJobRepository dispatchJobRepository;
    private final RiderOfferRepository riderOfferRepository;
    private final RiderAssignmentRepository riderAssignmentRepository;
    private final OrderTrackingEventRepository trackingEventRepository;
    private final TomatoLiveProperties properties;

    public DispatchEngineService(OrderRepository orderRepository,
                                 RestaurantRepository restaurantRepository,
                                 RiderRepository riderRepository,
                                 RiderGeoService riderGeoService,
                                 DispatchJobRepository dispatchJobRepository,
                                 RiderOfferRepository riderOfferRepository,
                                 RiderAssignmentRepository riderAssignmentRepository,
                                 OrderTrackingEventRepository trackingEventRepository,
                                 TomatoLiveProperties properties) {
        this.orderRepository = orderRepository;
        this.restaurantRepository = restaurantRepository;
        this.riderRepository = riderRepository;
        this.riderGeoService = riderGeoService;
        this.dispatchJobRepository = dispatchJobRepository;
        this.riderOfferRepository = riderOfferRepository;
        this.riderAssignmentRepository = riderAssignmentRepository;
        this.trackingEventRepository = trackingEventRepository;
        this.properties = properties;
    }

    @Transactional
    public void processOrderDispatch(UUID orderId) {
        Optional<OrderEntity> orderOpt = orderRepository.findByIdForUpdate(orderId);
        if (orderOpt.isEmpty()) {
            return;
        }
        OrderEntity order = orderOpt.get();

        DispatchJobEntity job = dispatchJobRepository.findByOrderIdForUpdate(orderId).orElseGet(() -> {
            DispatchJobEntity j = new DispatchJobEntity();
            j.setId(UUID.randomUUID());
            j.setOrderId(orderId);
            j.setStatus(DispatchJobStatus.QUEUED);
            return j;
        });

        // Idempotency & lifecycle guards
        if (order.getStatus() != OrderStatus.READY) {
            if (order.getStatus() == OrderStatus.CANCELLED) {
                job.setStatus(DispatchJobStatus.CANCELLED);
                dispatchJobRepository.save(job);
            } else if (order.getStatus() == OrderStatus.DELIVERED || order.getStatus() == OrderStatus.PICKED_UP) {
                job.setStatus(DispatchJobStatus.ASSIGNED);
                dispatchJobRepository.save(job);
            }
            return;
        }

        if (order.getAssignedRiderId() != null || riderAssignmentRepository.findByOrderIdAndActiveTrue(orderId).isPresent()) {
            job.setStatus(DispatchJobStatus.ASSIGNED);
            dispatchJobRepository.save(job);
            return;
        }

        // Prevent duplicate offers when duplicate queue events arrive
        if (riderOfferRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)) {
            log.debug("Order {} already has a PENDING offer; skipping duplicate dispatch event.", orderId);
            return;
        }

        RestaurantEntity restaurant = restaurantRepository.findById(order.getRestaurantId()).orElse(null);
        if (restaurant == null) {
            job.setStatus(DispatchJobStatus.DEAD_LETTER);
            job.setLastError("Restaurant not found for order " + orderId);
            dispatchJobRepository.save(job);
            return;
        }

        Instant now = Instant.now();
        Instant offlineCutoff = now.minusSeconds(properties.getDispatch().getRiderOfflineThresholdSeconds());
        double radiusKm = properties.getDispatch().getSearchRadiusKm();

        List<NearbyRiderCandidate> nearby = riderGeoService.findNearestRiders(
                restaurant.getLat(), restaurant.getLng(), radiusKm);

        Set<UUID> excludedRiders = new HashSet<>(riderOfferRepository.findExcludedRiderIdsForOrder(orderId));

        List<UUID> candidateIds = nearby.stream()
                .map(NearbyRiderCandidate::riderId)
                .filter(id -> !excludedRiders.contains(id))
                .toList();

        if (candidateIds.isEmpty()) {
            markExhaustedForRetry(job, now, "No nearby non-excluded riders in Redis GEO");
            return;
        }

        Map<UUID, RiderEntity> ridersById = riderRepository.findAllById(candidateIds).stream()
                .collect(Collectors.toMap(RiderEntity::getId, Function.identity()));

        // Count active PENDING offers per candidate rider so offers fan out across all idle riders
        // instead of flooding a single nearest rider beyond their remaining capacity
        Map<UUID, Long> pendingCountsByRider = new HashMap<>();
        for (Object[] row : riderOfferRepository.countActivePendingOffersByRider(candidateIds, now)) {
            pendingCountsByRider.put((UUID) row[0], ((Number) row[1]).longValue());
        }

        // Compute surge demand-to-rider ratio (Bonus 2)
        long activeDemand = orderRepository.countByStatusIn(List.of(OrderStatus.READY, OrderStatus.ACCEPTED));
        long availableRiders = Math.max(1L, riderRepository.countAvailableOnlineRiders(offlineCutoff));
        double demandRatio = (double) activeDemand / availableRiders;
        boolean surgeActive = demandRatio >= properties.getDispatch().getSurgeDemandRatioThreshold();

        ScoredCandidate best = null;
        for (NearbyRiderCandidate candidate : nearby) {
            RiderEntity rider = ridersById.get(candidate.riderId());
            if (rider == null) {
                continue;
            }
            long pendingOffers = pendingCountsByRider.getOrDefault(rider.getId(), 0L);
            if (!isRiderEligible(rider, offlineCutoff, pendingOffers)) {
                continue;
            }
            // Bonus 1: if rider already has an active order, verify batch compatibility
            if (rider.getActiveOrderCount() > 0 && !isBatchCompatible(rider.getId(), order, restaurant)) {
                continue;
            }

            double score = computeAssignmentScore(candidate.distanceKm(), rider, pendingOffers, surgeActive);
            if (best == null || score < best.score()) {
                best = new ScoredCandidate(rider, candidate.distanceKm(), score);
            }
        }

        if (best == null) {
            markExhaustedForRetry(job, now, "All nearby riders are offline, busy, at capacity, or excluded");
            return;
        }

        int offerTtl = properties.getDispatch().getOfferTtlSeconds();
        RiderOfferEntity offer = new RiderOfferEntity();
        offer.setId(UUID.randomUUID());
        offer.setOrderId(orderId);
        offer.setRiderId(best.rider().getId());
        offer.setStatus(OfferStatus.PENDING);
        offer.setOfferedAt(now);
        offer.setExpiresAt(now.plusSeconds(offerTtl));
        offer.setDistanceKm(best.distanceKm());
        offer.setScore(best.score());
        riderOfferRepository.save(offer);

        job.setStatus(DispatchJobStatus.OFFER_SENT);
        job.setAttemptCount(job.getAttemptCount() + 1);
        job.setNextRetryAt(null);
        job.setLastError(null);
        dispatchJobRepository.save(job);

        recordTrackingEvent(orderId, "dispatch_offer", order.getStatus().name(),
                "Offer sent to rider " + best.rider().getId() + " (distance=" +
                        String.format(Locale.US, "%.2f", best.distanceKm()) + " km, ttl=" + offerTtl + "s).");

        log.debug("Dispatched offer {} for order {} to rider {} (dist={} km, surge={})",
                offer.getId(), orderId, best.rider().getId(), best.distanceKm(), surgeActive);
    }

    private boolean isRiderEligible(RiderEntity rider, Instant offlineCutoff, long pendingOffers) {
        if (!rider.isOnline()) {
            return false;
        }
        if (rider.getLastSeenAt() == null || rider.getLastSeenAt().isBefore(offlineCutoff)) {
            return false;
        }
        return (rider.getActiveOrderCount() + pendingOffers) < rider.getCapacity();
    }

    /**
     * Bonus 1: Batch dispatch compatibility check.
     * Allows assigning a second order to a rider only if their existing active order
     * has a nearby pickup/dropoff within batchCompatibleMaxDistanceKm.
     */
    private boolean isBatchCompatible(UUID riderId, OrderEntity newOrder, RestaurantEntity newRestaurant) {
        List<RiderAssignmentEntity> activeAssignments = riderAssignmentRepository.findByRiderIdAndActiveTrue(riderId);
        if (activeAssignments.isEmpty()) {
            return true;
        }
        double maxBatchDistKm = properties.getDispatch().getBatchCompatibleMaxDistanceKm();
        for (RiderAssignmentEntity active : activeAssignments) {
            Optional<OrderEntity> existingOpt = orderRepository.findById(active.getOrderId());
            if (existingOpt.isEmpty()) {
                continue;
            }
            OrderEntity existing = existingOpt.get();
            Optional<RestaurantEntity> existingRestOpt = restaurantRepository.findById(existing.getRestaurantId());
            if (existingRestOpt.isEmpty()) {
                return false;
            }
            double pickupDist = GeoUtils.haversineKm(
                    existingRestOpt.get().getLat(), existingRestOpt.get().getLng(),
                    newRestaurant.getLat(), newRestaurant.getLng());
            double dropoffDist = GeoUtils.haversineKm(
                    existing.getDeliveryLat(), existing.getDeliveryLng(),
                    newOrder.getDeliveryLat(), newOrder.getDeliveryLng());
            if (pickupDist > maxBatchDistKm || dropoffDist > maxBatchDistKm * 1.5) {
                return false;
            }
        }
        return true;
    }

    /**
     * Bonus 2: Surge-aware transparent scoring. Lower score = better candidate.
     * Normal mode ranks by distance and strongly prefers idle riders with 0 pending offers;
     * under surge, lightly penalizes already-loaded riders while still allowing compatible batching.
     */
    private double computeAssignmentScore(double distanceKm, RiderEntity rider, long pendingOffers, boolean surgeActive) {
        double pendingPenalty = pendingOffers * 5.0;
        if (!surgeActive) {
            return distanceKm + pendingPenalty + (rider.getActiveOrderCount() * 0.5);
        }
        return distanceKm + pendingPenalty + (rider.getActiveOrderCount() * 0.25);
    }

    private void markExhaustedForRetry(DispatchJobEntity job, Instant now, String reason) {
        int nextAttempt = job.getAttemptCount() + 1;
        job.setAttemptCount(nextAttempt);
        job.setLastError(reason);
        job.setStatus(DispatchJobStatus.EXHAUSTED);
        if (nextAttempt >= properties.getDispatch().getMaxRetries() * 4) {
            job.setNextRetryAt(now.plusSeconds(5));
        } else {
            job.setNextRetryAt(now.plusSeconds(1));
        }
        dispatchJobRepository.save(job);
    }

    private void recordTrackingEvent(UUID orderId, String type, String status, String message) {
        OrderTrackingEventEntity event = new OrderTrackingEventEntity();
        event.setId(UUID.randomUUID());
        event.setOrderId(orderId);
        event.setEventType(type);
        event.setStatus(status);
        event.setMessage(message);
        trackingEventRepository.save(event);
    }

    private record ScoredCandidate(RiderEntity rider, double distanceKm, double score) {}
}
