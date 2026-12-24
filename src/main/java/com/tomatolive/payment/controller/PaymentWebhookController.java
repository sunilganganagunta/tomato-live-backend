package com.tomatolive.payment.controller;

import com.tomatolive.payment.dto.PaymentDtos.WebhookAckResponse;
import com.tomatolive.payment.service.PaymentWebhookService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/payments")
@Tag(name = "Payments", description = "Signed payment webhook verification and replay protection")
public class PaymentWebhookController {

    private final PaymentWebhookService webhookService;

    public PaymentWebhookController(PaymentWebhookService webhookService) {
        this.webhookService = webhookService;
    }

    @PostMapping("/webhook")
    @Operation(summary = "Process HMAC-SHA256 signed payment webhook")
    public ResponseEntity<WebhookAckResponse> handleWebhook(
            @RequestBody byte[] rawBody,
            @Parameter(
                    name = "X-Signature",
                    in = ParameterIn.HEADER,
                    required = true,
                    description = "Required HMAC-SHA256 signature in t=<unix-seconds>,v1=<hex> format over the exact raw request body.")
            @RequestHeader(value = "X-Signature", required = false) String signature) {
        return ResponseEntity.ok(webhookService.processWebhook(rawBody, signature));
    }
}
