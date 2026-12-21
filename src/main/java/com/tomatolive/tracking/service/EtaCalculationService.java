package com.tomatolive.tracking.service;

import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderGeoService;
import org.springframework.data.geo.Point;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * Deterministic distance-based ETA calculation using real rider coordinates (when available),
 * restaurant/delivery coordinates, configurable average speed, and demand-ratio surge buffer.
 */
@Service
public class EtaCalculationService {

    private final RestaurantRepository restaurantRepository;
    private final RiderGeoService riderGeoService;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final TomatoLiveProperties properties;

    public EtaCalculationService(RestaurantRepository restaurantRepository,
                                 RiderGeoService riderGeoService,
                                 OrderRepository orderRepository,
                                 RiderRepository riderRepository,
                                 TomatoLiveProperties properties) {
        this.restaurantRepository = restaurantRepository;
        this.riderGeoService = riderGeoService;
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.properties = properties;
    }

    public record EtaResult(int etaMinutes, String method, double distanceKm) {}

    public EtaResult calculateEta(OrderEntity order) {
        if (order.getStatus() == OrderStatus.DELIVERED || order.getStatus() == OrderStatus.CANCELLED) {
            return new EtaResult(0, "TERMINAL", 0.0);
        }

        RestaurantEntity restaurant = restaurantRepository.findById(order.getRestaurantId()).orElse(null);
        if (restaurant == null) {
            return new EtaResult(order.getEstimatedPrepMinutes(), "FALLBACK_PREP", 0.0);
        }

        double avgSpeedKmh = Math.max(5.0, properties.getTracking().getAvgSpeedKmh());
        double surgeMultiplier = computeSurgeMultiplier();
        double restToCustKm = GeoUtils.haversineKm(
                restaurant.getLat(), restaurant.getLng(),
                order.getDeliveryLat(), order.getDeliveryLng());

        Point riderPos = order.getAssignedRiderId() != null
                ? riderGeoService.getRiderCoordinates(order.getAssignedRiderId())
                : null;

        if (order.getStatus() == OrderStatus.PICKED_UP) {
            double remainingKm = riderPos != null
                    ? GeoUtils.haversineKm(riderPos.getY(), riderPos.getX(), order.getDeliveryLat(), order.getDeliveryLng())
                    : restToCustKm;
            double travelMinutes = (remainingKm / avgSpeedKmh) * 60.0 * surgeMultiplier;
            int eta = Math.max(1, (int) Math.ceil(travelMinutes));
            return new EtaResult(eta, riderPos != null ? "RIDER_TO_CUSTOMER" : "RESTAURANT_TO_CUSTOMER_FALLBACK", remainingKm);
        }

        // Before PICKED_UP: rider->restaurant (if assigned) + restaurant->customer + remaining prep
        double riderToRestKm = riderPos != null
                ? GeoUtils.haversineKm(riderPos.getY(), riderPos.getX(), restaurant.getLat(), restaurant.getLng())
                : 0.0;
        double totalDistanceKm = riderToRestKm + restToCustKm;
        double travelMinutes = (totalDistanceKm / avgSpeedKmh) * 60.0 * surgeMultiplier;

        double remainingPrepMin = 0.0;
        if (order.getStatus() == OrderStatus.PLACED || order.getStatus() == OrderStatus.ACCEPTED) {
            long elapsedMin = order.getAcceptedAt() != null
                    ? Duration.between(order.getAcceptedAt(), Instant.now()).toMinutes()
                    : 0;
            remainingPrepMin = Math.max(2.0, order.getEstimatedPrepMinutes() - elapsedMin);
        }

        double dispatchBuffer = order.getAssignedRiderId() == null ? 4.0 : 0.0;
        int eta = Math.max(2, (int) Math.ceil(travelMinutes + remainingPrepMin + dispatchBuffer));
        String method = riderPos != null ? "RIDER_TO_RESTAURANT_TO_CUSTOMER" : "DISTANCE_PLUS_PREP_FALLBACK";
        return new EtaResult(eta, method, totalDistanceKm);
    }

    private double computeSurgeMultiplier() {
        try {
            long activeOrders = orderRepository.countByStatusIn(List.of(OrderStatus.READY, OrderStatus.ACCEPTED));
            Instant cutoff = Instant.now().minusSeconds(properties.getDispatch().getRiderOfflineThresholdSeconds());
            long availableRiders = Math.max(1L, riderRepository.countAvailableOnlineRiders(cutoff));
            double ratio = (double) activeOrders / availableRiders;
            return ratio >= properties.getDispatch().getSurgeDemandRatioThreshold() ? 1.15 : 1.0;
        } catch (Exception e) {
            return 1.0;
        }
    }
}
