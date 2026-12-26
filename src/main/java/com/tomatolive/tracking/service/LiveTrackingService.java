package com.tomatolive.tracking.service;

import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.JwtService;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.RiderAssignmentEntity;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.dto.OrderDtos.OrderStatusChangedEvent;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.dto.RiderDtos.RiderLocationUpdatedEvent;
import com.tomatolive.rider.service.RiderGeoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.data.geo.Point;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Manages SSE subscriptions per order and streams initial state, live rider coordinates,
 * order status transitions, and recalculated ETA updates without cross-customer leaks.
 */
@Service
public class LiveTrackingService {

    private static final Logger log = LoggerFactory.getLogger(LiveTrackingService.class);

    private final OrderRepository orderRepository;
    private final RiderAssignmentRepository riderAssignmentRepository;
    private final RiderGeoService riderGeoService;
    private final EtaCalculationService etaService;
    private final TomatoLiveProperties properties;
    private final JwtService jwtService;

    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> subscribers = new ConcurrentHashMap<>();
    private final ExecutorService sseExecutor = Executors.newVirtualThreadPerTaskExecutor();

    public LiveTrackingService(OrderRepository orderRepository,
                               RiderAssignmentRepository riderAssignmentRepository,
                               RiderGeoService riderGeoService,
                               EtaCalculationService etaService,
                               TomatoLiveProperties properties,
                               JwtService jwtService) {
        this.orderRepository = orderRepository;
        this.riderAssignmentRepository = riderAssignmentRepository;
        this.riderGeoService = riderGeoService;
        this.etaService = etaService;
        this.properties = properties;
        this.jwtService = jwtService;
    }

    public SseEmitter subscribe(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = loadAuthorizedOrder(orderId, caller);

        SseEmitter emitter = new SseEmitter(properties.getTracking().getSseTimeoutMs());
        CopyOnWriteArrayList<SseEmitter> list = subscribers.computeIfAbsent(orderId, id -> new CopyOnWriteArrayList<>());
        list.add(emitter);

        Runnable cleanup = () -> removeEmitter(orderId, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        // Send initial tracking snapshot asynchronously after Spring MVC binds the SseEmitter async context
        sseExecutor.submit(() -> {
            try {
                Thread.sleep(30);
                sendInitialState(order, emitter);
                if (order.getStatus() == OrderStatus.DELIVERED || order.getStatus() == OrderStatus.CANCELLED) {
                    emitter.complete();
                }
            } catch (Exception ex) {
                removeEmitter(orderId, emitter);
            }
        });

        return emitter;
    }

    public String createTrackingToken(UUID orderId, AuthenticatedUser caller) {
        loadAuthorizedOrder(orderId, caller);
        return jwtService.generateTrackingToken(caller, orderId,
                properties.getTracking().getSessionTokenExpirationMs());
    }

    private OrderEntity loadAuthorizedOrder(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Order not found: " + orderId));
        if (caller.getRole() != RoleName.ADMIN &&
                !(caller.getRole() == RoleName.CUSTOMER && order.getCustomerId().equals(caller.getActorId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "You are not authorized to track this order.");
        }
        return order;
    }

    private void sendInitialState(OrderEntity order, SseEmitter emitter) {
        sendEventToEmitter(order.getId(), emitter, "order_status", Map.of(
                "order_id", order.getId().toString(),
                "status", order.getStatus().name(),
                "timestamp", Instant.now().toString()
        ));

        if (order.getAssignedRiderId() != null) {
            Point pos = riderGeoService.getRiderCoordinates(order.getAssignedRiderId());
            if (pos != null) {
                sendEventToEmitter(order.getId(), emitter, "rider_location", Map.of(
                        "lat", pos.getY(),
                        "lng", pos.getX(),
                        "timestamp", Instant.now().toString()
                ));
            }
        }

        EtaCalculationService.EtaResult eta = etaService.calculateEta(order);
        sendEventToEmitter(order.getId(), emitter, "eta_update", Map.of(
                "eta_minutes", eta.etaMinutes(),
                "method", eta.method(),
                "timestamp", Instant.now().toString()
        ));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderStatusChanged(OrderStatusChangedEvent event) {
        if (!subscribers.containsKey(event.orderId())) {
            return;
        }
        broadcast(event.orderId(), "order_status", Map.of(
                "order_id", event.orderId().toString(),
                "status", event.newStatus().name(),
                "timestamp", event.timestamp().toString()
        ));

        orderRepository.findById(event.orderId()).ifPresent(order -> {
            EtaCalculationService.EtaResult eta = etaService.calculateEta(order);
            broadcast(event.orderId(), "eta_update", Map.of(
                    "eta_minutes", eta.etaMinutes(),
                    "method", eta.method(),
                    "timestamp", Instant.now().toString()
            ));
            if (order.getStatus() == OrderStatus.DELIVERED || order.getStatus() == OrderStatus.CANCELLED) {
                completeAll(event.orderId());
            }
        });
    }

    @EventListener
    public void onRiderLocationUpdated(RiderLocationUpdatedEvent event) {
        if (subscribers.isEmpty()) {
            return;
        }
        List<RiderAssignmentEntity> activeAssignments =
                riderAssignmentRepository.findByRiderIdAndActiveTrue(event.riderId());
        for (RiderAssignmentEntity assignment : activeAssignments) {
            UUID orderId = assignment.getOrderId();
            if (!subscribers.containsKey(orderId)) {
                continue;
            }
            broadcast(orderId, "rider_location", Map.of(
                    "lat", event.lat(),
                    "lng", event.lng(),
                    "timestamp", event.timestamp().toString()
            ));
            orderRepository.findById(orderId).ifPresent(order -> {
                EtaCalculationService.EtaResult eta = etaService.calculateEta(order);
                broadcast(orderId, "eta_update", Map.of(
                        "eta_minutes", eta.etaMinutes(),
                        "method", eta.method(),
                        "timestamp", Instant.now().toString()
                ));
            });
        }
    }

    private void broadcast(UUID orderId, String eventName, Object data) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(orderId);
        if (list == null || list.isEmpty()) {
            return;
        }
        for (SseEmitter emitter : list) {
            sendEventToEmitter(orderId, emitter, eventName, data);
        }
    }

    private void sendEventToEmitter(UUID orderId, SseEmitter emitter, String eventName, Object data) {
        try {
            emitter.send(SseEmitter.event().name(eventName).data(data));
        } catch (IOException | IllegalStateException ex) {
            log.debug("Closing broken SSE emitter for order {}", orderId);
            removeEmitter(orderId, emitter);
        }
    }

    private void completeAll(UUID orderId) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.remove(orderId);
        if (list != null) {
            for (SseEmitter emitter : list) {
                try {
                    emitter.complete();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private void removeEmitter(UUID orderId, SseEmitter emitter) {
        CopyOnWriteArrayList<SseEmitter> list = subscribers.get(orderId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                subscribers.remove(orderId, list);
            }
        }
    }
}
