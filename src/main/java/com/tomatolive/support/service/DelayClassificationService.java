package com.tomatolive.support.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.DispatchJobEntity;
import com.tomatolive.dispatch.domain.DispatchJobStatus;
import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderAssignmentEntity;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.domain.PaymentStatus;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.support.domain.DelayCategory;
import com.tomatolive.support.domain.DelayClassificationEntity;
import com.tomatolive.support.dto.SupportDtos.DelayClassificationResult;
import com.tomatolive.support.repository.DelayClassificationRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Classifies order delays deterministically using real database timestamps,
 * dispatch job state, and rider offer outcomes, returning verifiable evidence.
 */
@Service
public class DelayClassificationService {

    private final DispatchJobRepository dispatchJobRepository;
    private final RiderOfferRepository riderOfferRepository;
    private final RiderAssignmentRepository riderAssignmentRepository;
    private final RestaurantRepository restaurantRepository;
    private final DelayClassificationRepository delayClassificationRepository;
    private final TomatoLiveProperties properties;
    private final ObjectMapper objectMapper;

    public DelayClassificationService(DispatchJobRepository dispatchJobRepository,
                                      RiderOfferRepository riderOfferRepository,
                                      RiderAssignmentRepository riderAssignmentRepository,
                                      RestaurantRepository restaurantRepository,
                                      DelayClassificationRepository delayClassificationRepository,
                                      TomatoLiveProperties properties,
                                      ObjectMapper objectMapper) {
        this.dispatchJobRepository = dispatchJobRepository;
        this.riderOfferRepository = riderOfferRepository;
        this.riderAssignmentRepository = riderAssignmentRepository;
        this.restaurantRepository = restaurantRepository;
        this.delayClassificationRepository = delayClassificationRepository;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public DelayClassificationResult classify(OrderEntity order) {
        Instant now = Instant.now();
        Map<String, Object> evidence = new LinkedHashMap<>();
        evidence.put("order_id", order.getId().toString());
        evidence.put("status", order.getStatus().name());
        evidence.put("payment_status", order.getPaymentStatus().name());
        evidence.put("created_at", order.getCreatedAt().toString());

        DelayCategory category = DelayCategory.UNKNOWN;
        double confidence = 0.7;
        String summary;

        if (order.getPaymentStatus() != PaymentStatus.PAID) {
            long waitSec = Duration.between(order.getCreatedAt(), now).toSeconds();
            evidence.put("seconds_since_created", waitSec);
            if (waitSec > 120 || order.getPaymentStatus() == PaymentStatus.FAILED) {
                category = DelayCategory.PAYMENT_DELAY;
                confidence = 0.95;
                summary = "Order has not completed payment (" + order.getPaymentStatus() + ") after " + waitSec + " seconds.";
            } else {
                summary = "Order is awaiting payment confirmation (" + waitSec + "s elapsed).";
            }
        } else if (order.getStatus() == OrderStatus.ACCEPTED) {
            Instant base = order.getAcceptedAt() != null ? order.getAcceptedAt() : order.getCreatedAt();
            long prepElapsedMin = Duration.between(base, now).toMinutes();
            evidence.put("accepted_at", base.toString());
            evidence.put("prep_elapsed_minutes", prepElapsedMin);
            evidence.put("estimated_prep_minutes", order.getEstimatedPrepMinutes());
            if (prepElapsedMin > order.getEstimatedPrepMinutes()) {
                category = DelayCategory.RESTAURANT_PREPARATION_DELAY;
                confidence = 0.92;
                summary = "Restaurant preparation has taken " + prepElapsedMin + " min (estimated " +
                        order.getEstimatedPrepMinutes() + " min).";
            } else {
                summary = "Restaurant is currently preparing your food (" + prepElapsedMin + "/" +
                        order.getEstimatedPrepMinutes() + " min).";
            }
        } else if (order.getStatus() == OrderStatus.READY && order.getAssignedRiderId() == null) {
            DispatchJobEntity job = dispatchJobRepository.findByOrderId(order.getId()).orElse(null);
            List<RiderOfferEntity> offers = riderOfferRepository.findByOrderId(order.getId());
            long rejectedOrExpired = offers.stream()
                    .filter(o -> o.getStatus() == OfferStatus.REJECTED || o.getStatus() == OfferStatus.EXPIRED)
                    .count();
            long readySec = order.getReadyAt() != null ? Duration.between(order.getReadyAt(), now).toSeconds() : 0;

            evidence.put("ready_elapsed_seconds", readySec);
            evidence.put("dispatch_job_status", job != null ? job.getStatus().name() : "NONE");
            evidence.put("total_offers", offers.size());
            evidence.put("rejected_or_expired_offers", rejectedOrExpired);
            if (job != null && job.getLastError() != null) {
                evidence.put("dispatch_note", job.getLastError());
            }

            if (job != null && (job.getStatus() == DispatchJobStatus.EXHAUSTED || job.getStatus() == DispatchJobStatus.DEAD_LETTER)) {
                category = DelayCategory.NO_RIDER_AVAILABLE;
                confidence = 0.95;
                summary = "No eligible online rider is currently available near the restaurant (" + job.getLastError() + ").";
            } else if (rejectedOrExpired > 0 || readySec > 45) {
                category = DelayCategory.RIDER_ASSIGNMENT_DELAY;
                confidence = 0.90;
                summary = "Order is ready and awaiting rider confirmation (" + rejectedOrExpired +
                        " offer(s) expired/rejected, " + readySec + "s since READY).";
            } else {
                category = DelayCategory.RIDER_ASSIGNMENT_DELAY;
                confidence = 0.75;
                summary = "Order was just marked READY and is actively being offered to nearby riders.";
            }
        } else if (order.getStatus() == OrderStatus.READY && order.getAssignedRiderId() != null) {
            RiderAssignmentEntity assignment = riderAssignmentRepository.findByOrderIdAndActiveTrue(order.getId()).orElse(null);
            long waitPickupMin = assignment != null ? Duration.between(assignment.getAssignedAt(), now).toMinutes() : 0;
            evidence.put("assigned_rider_id", order.getAssignedRiderId().toString());
            evidence.put("minutes_since_assigned", waitPickupMin);
            if (waitPickupMin > 8) {
                category = DelayCategory.RIDER_TRAVEL_DELAY;
                confidence = 0.88;
                summary = "Assigned rider is en route to the restaurant (" + waitPickupMin + " min since assignment).";
            } else {
                summary = "Rider is assigned and heading to the restaurant for pickup.";
            }
        } else if (order.getStatus() == OrderStatus.PICKED_UP) {
            Instant pickedAt = order.getPickedUpAt() != null ? order.getPickedUpAt() : now;
            long travelElapsedMin = Duration.between(pickedAt, now).toMinutes();
            double expectedMin = estimateExpectedTravelMinutes(order);
            evidence.put("picked_up_at", pickedAt.toString());
            evidence.put("travel_elapsed_minutes", travelElapsedMin);
            evidence.put("expected_travel_minutes", Math.round(expectedMin));
            if (travelElapsedMin > expectedMin + 5) {
                category = DelayCategory.RIDER_TRAVEL_DELAY;
                confidence = 0.90;
                summary = "Rider has been in transit for " + travelElapsedMin + " min (expected ~" +
                        Math.round(expectedMin) + " min).";
            } else {
                summary = "Rider has picked up your order and is on the way (" + travelElapsedMin + " min elapsed).";
            }
        } else if (order.getStatus() == OrderStatus.DELIVERED) {
            summary = "Order has already been delivered at " + order.getDeliveredAt() + ".";
        } else if (order.getStatus() == OrderStatus.CANCELLED) {
            summary = "Order was cancelled" + (order.getCancellationReason() != null
                    ? ": " + order.getCancellationReason() : ".");
        } else {
            summary = "Order is in " + order.getStatus() + " status with no detected delay.";
        }

        persistClassification(order.getId(), category, confidence, evidence, summary);
        return new DelayClassificationResult(category, confidence, summary, evidence);
    }

    private double estimateExpectedTravelMinutes(OrderEntity order) {
        return restaurantRepository.findById(order.getRestaurantId())
                .map(r -> {
                    double km = GeoUtils.haversineKm(r.getLat(), r.getLng(), order.getDeliveryLat(), order.getDeliveryLng());
                    return (km / Math.max(5.0, properties.getTracking().getAvgSpeedKmh())) * 60.0;
                })
                .orElse(15.0);
    }

    private void persistClassification(UUID orderId, DelayCategory category, double confidence,
                                       Map<String, Object> evidence, String summary) {
        try {
            DelayClassificationEntity entity = new DelayClassificationEntity();
            entity.setId(UUID.randomUUID());
            entity.setOrderId(orderId);
            entity.setCategory(category);
            entity.setConfidence(confidence);
            entity.setEvidenceJson(objectMapper.writeValueAsString(evidence));
            entity.setSummary(summary);
            delayClassificationRepository.save(entity);
        } catch (Exception ignored) {
        }
    }
}
