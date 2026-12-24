package com.tomatolive.support.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.SecurityUtils;
import com.tomatolive.support.dto.SupportDtos.SupportAskRequest;
import com.tomatolive.support.dto.SupportDtos.SupportAskResponse;
import com.tomatolive.support.service.AiSupportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/support")
@Tag(name = "AI Customer Support", description = "Tool-grounded order status, location, ETA, and delay classification")
@SecurityRequirement(name = "bearerAuth")
public class SupportController {

    private final AiSupportService aiSupportService;

    public SupportController(AiSupportService aiSupportService) {
        this.aiSupportService = aiSupportService;
    }

    @PostMapping("/ask")
    @Operation(summary = "Ask the AI support assistant about your order")
    public ResponseEntity<SupportAskResponse> ask(@Valid @RequestBody SupportAskRequest request) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(aiSupportService.ask(request, caller));
    }
}
