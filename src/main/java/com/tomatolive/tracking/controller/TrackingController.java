package com.tomatolive.tracking.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.SecurityUtils;
import com.tomatolive.tracking.service.LiveTrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Live Tracking", description = "Real-time SSE tracking for order status, rider coordinates, and ETA")
public class TrackingController {

    private final LiveTrackingService liveTrackingService;

    public TrackingController(LiveTrackingService liveTrackingService) {
        this.liveTrackingService = liveTrackingService;
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(summary = "Subscribe to real-time SSE updates for an order")
    public SseEmitter trackOrder(@PathVariable UUID id) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return liveTrackingService.subscribe(id, caller);
    }
}
