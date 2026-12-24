package com.tomatolive.dispatch.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.SecurityUtils;
import com.tomatolive.dispatch.dto.DispatchDtos.OfferActionResponse;
import com.tomatolive.dispatch.dto.DispatchDtos.RiderOffersResponse;
import com.tomatolive.dispatch.service.OfferManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/riders")
@Tag(name = "Rider Offers & Dispatch", description = "Rider offer retrieval, acceptance, and rejection")
@SecurityRequirement(name = "bearerAuth")
public class RiderOfferController {

    private final OfferManagementService offerManagementService;

    public RiderOfferController(OfferManagementService offerManagementService) {
        this.offerManagementService = offerManagementService;
    }

    @GetMapping("/{id}/offers")
    @PreAuthorize("hasAnyRole('RIDER', 'ADMIN')")
    @Operation(summary = "Get active pending delivery offers for the authenticated rider")
    public ResponseEntity<RiderOffersResponse> getOffers(@PathVariable UUID id) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(offerManagementService.getOffersForRider(id, caller));
    }

    @PostMapping("/{id}/offers/{offerId}/accept")
    @PreAuthorize("hasAnyRole('RIDER', 'ADMIN')")
    @Operation(summary = "Accept a pending delivery offer (transactionally enforces 30s TTL, capacity, and single assignment)")
    public ResponseEntity<OfferActionResponse> acceptOffer(@PathVariable UUID id,
                                                           @PathVariable UUID offerId) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(offerManagementService.acceptOffer(id, offerId, caller));
    }

    @PostMapping("/{id}/offers/{offerId}/reject")
    @PreAuthorize("hasAnyRole('RIDER', 'ADMIN')")
    @Operation(summary = "Reject a pending delivery offer and trigger dispatch to next eligible rider")
    public ResponseEntity<OfferActionResponse> rejectOffer(@PathVariable UUID id,
                                                           @PathVariable UUID offerId) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(offerManagementService.rejectOffer(id, offerId, caller));
    }
}
