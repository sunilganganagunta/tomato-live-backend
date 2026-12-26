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
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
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

    private static final long SURGE_CACHE_NANOS = 250_000_000L;

    private final OrderRepository orderRepository;
    private final RestaurantRepository restaurantRepository;
    private final RiderRepository riderRepository;
    private final RiderGeoService riderGeoService;
    private final DispatchJobRepository dispatchJobRepository;
    private final RiderOfferRepository riderOfferRepository;
    private final RiderAssignmentRepository riderAssignmentRepository;
    private final OrderTrackingEventRepository trackingEventRepository;
    private final TomatoLiveProperties properties;
    private final Object inFlightLock = new Object();
    private final Map<UUID, Integer> inFlightOffers = new ConcurrentHashMap<>();
    private volatile SurgeSnapshot lastSurgeSnapshot;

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

        List<NearbyRiderCandidate> filteredCandidates = nearby.stream()
                .filter(c -> !excludedRiders.contains(c.riderId()))
                .toList();

        if (filteredCandidates.isEmpty()) {
            markExhaustedForRetry(job, now, "No nearby non-excluded riders in Redis GEO");
            return;
        }

        // Compute surge demand-to-rider ratio (Bonus 2) with short burst cache
        boolean surgeActive = isSurgeActive(offlineCutoff);

        boolean sortedAscByDistance = isSortedAscendingByDistance(filteredCandidates);
        ScoredCandidate best = null;
        Set<UUID> skipRiders = new HashSet<>();
        for (int attempt = 0; attempt < 3; attempt++) {
            best = selectBestCandidate(filteredCandidates, sortedAscByDistance, order, restaurant,
                    offlineCutoff, surgeActive, now, skipRiders);
            if (best == null) {
                break;
            }
            if (tryReserveInFlightSlot(best.rider(), best.pendingOffers())) {
                break;
            }
            skipRiders.add(best.rider().getId());
            best = null;
        }

        if (best == null) {
            markExhaustedForRetry(job, now, "All nearby riders are offline, busy, at capacity, or excluded");
            return;
        }

        UUID reservedRiderId = best.rider().getId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    releaseInFlightSlot(reservedRiderId);
                }
            });
        } else {
            // Release immediately in non-transactional unit tests
            releaseInFlightSlot(reservedRiderId);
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

    private boolean isSortedAscendingByDistance(List<NearbyRiderCandidate> candidates) {
        double prev = 0.0;
        for (NearbyRiderCandidate c : candidates) {
            if (c.distanceKm() < prev) {
                return false;
            }
            prev = c.distanceKm();
        }
        return true;
    }

    @Transactional
    public void markDeadLetter(UUID orderId, String reason) {
        dispatchJobRepository.findByOrderIdForUpdate(orderId).ifPresent(job -> {
            if (job.getStatus() == DispatchJobStatus.QUEUED || job.getStatus() == DispatchJobStatus.EXHAUSTED) {
                job.setStatus(DispatchJobStatus.DEAD_LETTER);
                job.setLastError(reason);
                dispatchJobRepository.save(job);
            }
        });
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

    private ScoredCandidate selectBestCandidate(List<NearbyRiderCandidate> filteredCandidates,
                                                 boolean sortedAscByDistance,
                                                 OrderEntity order,
                                                 RestaurantEntity restaurant,
                                                 Instant offlineCutoff,
                                                 boolean surgeActive,
                                                 Instant now,
                                                 Set<UUID> skipRiders) {
        ScoredCandidate best = null;
        int chunkSize = 25;
        for (int start = 0; start < filteredCandidates.size(); start += chunkSize) {
            List<NearbyRiderCandidate> chunk = filteredCandidates.subList(
                    start, Math.min(filteredCandidates.size(), start + chunkSize));
            if (sortedAscByDistance && best != null && chunk.get(0).distanceKm() >= best.score()) {
                break;
            }

            List<UUID> chunkIds = chunk.stream()
                    .map(NearbyRiderCandidate::riderId)
                    .filter(id -> !skipRiders.contains(id))
                    .toList();
            if (chunkIds.isEmpty()) {
                continue;
            }

            Map<UUID, RiderEntity> ridersById = riderRepository.findAllById(chunkIds).stream()
                    .collect(Collectors.toMap(RiderEntity::getId, Function.identity()));

            // Count active PENDING offers per candidate rider so offers fan out across all idle riders
            // instead of flooding a single nearest rider beyond their remaining capacity
            Map<UUID, Long> pendingCountsByRider = new HashMap<>();
            for (Object[] row : riderOfferRepository.countActivePendingOffersByRider(chunkIds, now)) {
                pendingCountsByRider.put((UUID) row[0], ((Number) row[1]).longValue());
            }

            for (NearbyRiderCandidate candidate : chunk) {
                if (skipRiders.contains(candidate.riderId())) {
                    continue;
                }
                // nearby is sorted ascending by distanceKm >= 0 and all score penalties are >= 0,
                // so score >= candidate.distanceKm() always holds; once distanceKm >= best.score(),
                // no subsequent candidate can achieve a lower score (even under surge pricing).
                if (sortedAscByDistance && best != null && candidate.distanceKm() >= best.score()) {
                    break;
                }
                RiderEntity rider = ridersById.get(candidate.riderId());
                if (rider == null) {
                    continue;
                }
                long dbPending = pendingCountsByRider.getOrDefault(rider.getId(), 0L);
                long effectivePending = pendingCountsOf(rider.getId(), dbPending);
                if (!isRiderEligible(rider, offlineCutoff, effectivePending)) {
                    continue;
                }
                double score = computeAssignmentScore(candidate.distanceKm(), rider, effectivePending, surgeActive);
                if (best != null && score >= best.score()) {
                    continue;
                }
                // Bonus 1: verify batch compatibility only when this active rider can beat current best
                if (rider.getActiveOrderCount() > 0 && !isBatchCompatible(rider.getId(), order, restaurant)) {
                    continue;
                }
                best = new ScoredCandidate(rider, candidate.distanceKm(), score, dbPending);
            }
        }
        return best;
    }

    private boolean isSurgeActive(Instant offlineCutoff) {
        long nowNanos = System.nanoTime();
        SurgeSnapshot snap = lastSurgeSnapshot;
        if (snap == null || (nowNanos - snap.capturedAtNanos()) >= SURGE_CACHE_NANOS) {
            long activeDemand = orderRepository.countByStatusIn(List.of(OrderStatus.READY, OrderStatus.ACCEPTED));
            long availableRiders = Math.max(1L, riderRepository.countAvailableOnlineRiders(offlineCutoff));
            snap = new SurgeSnapshot((double) activeDemand / availableRiders, nowNanos);
            lastSurgeSnapshot = snap;
        }
        return snap.demandRatio() >= properties.getDispatch().getSurgeDemandRatioThreshold();
    }

    private long pendingCountsOf(UUID riderId, long dbPending) {
        return dbPending + inFlightOffers.getOrDefault(riderId, 0);
    }

    private boolean tryReserveInFlightSlot(RiderEntity rider, long dbPending) {
        synchronized (inFlightLock) {
            int inFlight = inFlightOffers.getOrDefault(rider.getId(), 0);
            if (rider.getActiveOrderCount() + dbPending + inFlight >= rider.getCapacity()) {
                return false;
            }
            inFlightOffers.put(rider.getId(), inFlight + 1);
            return true;
        }
    }

    private void releaseInFlightSlot(UUID riderId) {
        synchronized (inFlightLock) {
            Integer current = inFlightOffers.get(riderId);
            if (current == null || current <= 1) {
                inFlightOffers.remove(riderId);
            } else {
                inFlightOffers.put(riderId, current - 1);
            }
        }
    }

    private record ScoredCandidate(RiderEntity rider, double distanceKm, double score, long pendingOffers) {}
    private record SurgeSnapshot(double demandRatio, long capturedAtNanos) {}
}
