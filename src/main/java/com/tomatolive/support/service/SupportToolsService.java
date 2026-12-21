package com.tomatolive.support.service;

import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.service.RiderGeoService;
import com.tomatolive.support.dto.SupportDtos.DelayClassificationResult;
import com.tomatolive.tracking.domain.OrderTrackingEventEntity;
import com.tomatolive.tracking.repository.OrderTrackingEventRepository;
import com.tomatolive.tracking.service.EtaCalculationService;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Controlled backend tools invoked by the AI Customer Support module.
 * Every tool enforces strict customer ownership and reads real PostgreSQL/Redis state.
 */
@Service
public class SupportToolsService {

    private final OrderRepository orderRepository;
    private final RiderGeoService riderGeoService;
    private final EtaCalculationService etaService;
    private final OrderTrackingEventRepository trackingEventRepository;
    private final DelayClassificationService delayClassificationService;

    public SupportToolsService(OrderRepository orderRepository,
                               RiderGeoService riderGeoService,
                               EtaCalculationService etaService,
                               OrderTrackingEventRepository trackingEventRepository,
                               DelayClassificationService delayClassificationService) {
        this.orderRepository = orderRepository;
        this.riderGeoService = riderGeoService;
        this.etaService = etaService;
        this.trackingEventRepository = trackingEventRepository;
        this.delayClassificationService = delayClassificationService;
    }

    public OrderEntity loadAuthorizedOrder(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Order not found: " + orderId));
        if (caller.getRole() != RoleName.ADMIN &&
                !(caller.getRole() == RoleName.CUSTOMER && order.getCustomerId().equals(caller.getActorId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "You are not authorized to access support data for this order.");
        }
        return order;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getOrderDetails(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("order_id", order.getId().toString());
        map.put("status", order.getStatus().name());
        map.put("payment_status", order.getPaymentStatus().name());
        map.put("total", order.getTotal());
        map.put("assigned_rider_id", order.getAssignedRiderId() != null ? order.getAssignedRiderId().toString() : null);
        map.put("created_at", order.getCreatedAt().toString());
        map.put("delivery_address", order.getDeliveryAddress());
        return map;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getOrderStatus(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        return Map.of(
                "order_id", order.getId().toString(),
                "status", order.getStatus().name(),
                "payment_status", order.getPaymentStatus().name(),
                "dispatched", order.getAssignedRiderId() != null
        );
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getRiderLocation(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        if (order.getAssignedRiderId() == null) {
            return Map.of("available", false, "reason", "No rider is currently assigned to this order.");
        }
        Point point = riderGeoService.getRiderCoordinates(order.getAssignedRiderId());
        if (point == null) {
            return Map.of("available", false, "rider_id", order.getAssignedRiderId().toString(),
                    "reason", "Rider coordinates are currently unavailable.");
        }
        return Map.of(
                "available", true,
                "rider_id", order.getAssignedRiderId().toString(),
                "lat", point.getY(),
                "lng", point.getX()
        );
    }

    @Transactional(readOnly = true)
    public Map<String, Object> getOrderETA(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        EtaCalculationService.EtaResult eta = etaService.calculateEta(order);
        return Map.of(
                "order_id", order.getId().toString(),
                "eta_minutes", eta.etaMinutes(),
                "method", eta.method(),
                "distance_km", Math.round(eta.distanceKm() * 100.0) / 100.0
        );
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> getOrderTimeline(UUID orderId, AuthenticatedUser caller) {
        loadAuthorizedOrder(orderId, caller);
        List<OrderTrackingEventEntity> events = trackingEventRepository.findByOrderIdOrderByCreatedAtAsc(orderId);
        return events.stream().map(e -> {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("event_type", e.getEventType());
            m.put("status", e.getStatus());
            m.put("message", e.getMessage());
            m.put("timestamp", e.getCreatedAt().toString());
            return m;
        }).toList();
    }

    @Transactional
    public DelayClassificationResult classifyDelayReason(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);
        return delayClassificationService.classify(order);
    }
}
