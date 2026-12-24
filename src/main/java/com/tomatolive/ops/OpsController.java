package com.tomatolive.ops;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.repository.RiderRepository;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.boot.actuate.health.Health;
import org.springframework.boot.actuate.health.HealthIndicator;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/ops")
@Tag(name = "Operations", description = "Operational metrics and dispatch health visibility")
@SecurityRequirement(name = "bearerAuth")
public class OpsController {

    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final TomatoLiveProperties properties;

    public OpsController(OrderRepository orderRepository,
                         RiderRepository riderRepository,
                         TomatoLiveProperties properties) {
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.properties = properties;
    }

    @GetMapping("/metrics")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "Operational snapshot of orders, available riders, and surge ratio (ADMIN only)")
    public ResponseEntity<Map<String, Object>> metrics() {
        Instant cutoff = Instant.now().minusSeconds(properties.getDispatch().getRiderOfflineThresholdSeconds());
        long activeOrders = orderRepository.countByStatusIn(List.of(OrderStatus.ACCEPTED, OrderStatus.READY, OrderStatus.PICKED_UP));
        long readyOrders = orderRepository.countByStatusIn(List.of(OrderStatus.READY));
        long availableRiders = riderRepository.countAvailableOnlineRiders(cutoff);
        double demandRatio = (double) readyOrders / Math.max(1L, availableRiders);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("active_orders", activeOrders);
        result.put("ready_orders", readyOrders);
        result.put("available_online_riders", availableRiders);
        result.put("demand_to_rider_ratio", Math.round(demandRatio * 100.0) / 100.0);
        result.put("surge_active", demandRatio >= properties.getDispatch().getSurgeDemandRatioThreshold());
        result.put("timestamp", Instant.now().toString());
        return ResponseEntity.ok(result);
    }

    @GetMapping("/riders")
    @PreAuthorize("hasRole('ADMIN')")
    @Operation(summary = "List rider statuses and coordinates for operations monitoring (ADMIN only)")
    public ResponseEntity<List<Map<String, Object>>> riders() {
        List<Map<String, Object>> result = riderRepository.findAll().stream()
                .map(r -> {
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", r.getId());
                    m.put("name", r.getName());
                    m.put("online", r.isOnline());
                    m.put("capacity", r.getCapacity());
                    m.put("active_order_count", r.getActiveOrderCount());
                    m.put("last_seen_at", r.getLastSeenAt());
                    m.put("current_lat", r.getCurrentLat());
                    m.put("current_lng", r.getCurrentLng());
                    return m;
                })
                .toList();
        return ResponseEntity.ok(result);
    }

    @Component("dispatchWorker")
    public static class DispatchHealthIndicator implements HealthIndicator {

        private final StringRedisTemplate redisTemplate;
        private final TomatoLiveProperties properties;

        public DispatchHealthIndicator(StringRedisTemplate redisTemplate, TomatoLiveProperties properties) {
            this.redisTemplate = redisTemplate;
            this.properties = properties;
        }

        @Override
        public Health health() {
            boolean redisUp = false;
            try {
                String pong = redisTemplate.getConnectionFactory() != null
                        ? redisTemplate.getConnectionFactory().getConnection().ping()
                        : null;
                redisUp = "PONG".equalsIgnoreCase(pong);
            } catch (Exception ignored) {
            }
            Health.Builder builder = redisUp ? Health.up() : Health.down();
            return builder
                    .withDetail("workerEnabled", properties.getDispatch().isWorkerEnabled())
                    .withDetail("streamKey", properties.getDispatch().getStreamKey())
                    .withDetail("redisPing", redisUp ? "PONG" : "UNAVAILABLE")
                    .build();
        }
    }
}
