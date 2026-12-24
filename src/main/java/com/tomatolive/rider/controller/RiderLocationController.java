package com.tomatolive.rider.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.SecurityUtils;
import com.tomatolive.rider.dto.RiderDtos.LocationUpdateRequest;
import com.tomatolive.rider.dto.RiderDtos.LocationUpdateResponse;
import com.tomatolive.rider.service.RiderLocationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Riders", description = "Rider live location pings and availability")
@SecurityRequirement(name = "bearerAuth")
public class RiderLocationController {

    private final RiderLocationService riderLocationService;

    public RiderLocationController(RiderLocationService riderLocationService) {
        this.riderLocationService = riderLocationService;
    }

    @PostMapping("/{id}/location")
    @PreAuthorize("hasAnyRole('RIDER', 'ADMIN')")
    @Operation(summary = "Update rider GPS coordinates (stores in Redis GEO and refreshes 60s online TTL)")
    public ResponseEntity<LocationUpdateResponse> updateLocation(
            @PathVariable UUID id,
            @Valid @RequestBody LocationUpdateRequest request) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(riderLocationService.updateLocation(id, request, caller));
    }
}
