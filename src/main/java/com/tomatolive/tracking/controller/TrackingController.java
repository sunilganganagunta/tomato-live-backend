package com.tomatolive.tracking.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.SecurityUtils;
import com.tomatolive.tracking.service.LiveTrackingService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.MediaType;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import com.tomatolive.config.TomatoLiveProperties;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.time.Duration;
import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Live Tracking", description = "Real-time SSE tracking for order status, rider coordinates, and ETA")
public class TrackingController {

    private final LiveTrackingService liveTrackingService;
    private final TomatoLiveProperties properties;

    public TrackingController(LiveTrackingService liveTrackingService, TomatoLiveProperties properties) {
        this.liveTrackingService = liveTrackingService;
        this.properties = properties;
    }

    @PostMapping("/{id}/track-session")
    @Operation(
            summary = "Create a short-lived HttpOnly cookie for browser EventSource tracking",
            security = @SecurityRequirement(name = "bearerAuth"))
    public ResponseEntity<Void> createTrackingSession(@PathVariable UUID id) {
        String token = liveTrackingService.createTrackingToken(id, SecurityUtils.currentUser());
        ResponseCookie cookie = ResponseCookie.from("TOMATO_TRACKING", token)
                .httpOnly(true)
                .secure(properties.getTracking().isSecureCookie())
                .sameSite("Strict")
                .path("/api/orders/" + id + "/track")
                .maxAge(Duration.ofMillis(properties.getTracking().getSessionTokenExpirationMs()))
                .build();
        return ResponseEntity.noContent()
                .header(HttpHeaders.SET_COOKIE, cookie.toString())
                .cacheControl(CacheControl.noStore())
                .build();
    }

    @GetMapping(value = "/{id}/track", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @Operation(
            summary = "Subscribe to real-time SSE updates for an order",
            security = {
                    @SecurityRequirement(name = "bearerAuth"),
                    @SecurityRequirement(name = "trackingCookieAuth")
            })
    public SseEmitter trackOrder(@PathVariable UUID id) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return liveTrackingService.subscribe(id, caller);
    }
}
