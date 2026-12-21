package com.tomatolive.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.payment.domain.PaymentEntity;
import com.tomatolive.payment.domain.PaymentWebhookEventEntity;
import com.tomatolive.payment.dto.PaymentDtos.WebhookAckResponse;
import com.tomatolive.payment.dto.PaymentDtos.WebhookPayload;
import com.tomatolive.payment.repository.PaymentRepository;
import com.tomatolive.payment.repository.PaymentWebhookEventRepository;
import com.tomatolive.tracking.domain.OrderTrackingEventEntity;
import com.tomatolive.tracking.repository.OrderTrackingEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

/**
 * Verifies Stripe-style HMAC-SHA256 webhook signatures against the exact raw request body,
 * prevents replay attacks using timestamp tolerance + unique event IDs,
 * and updates order/payment state idempotently.
 */
@Service
public class PaymentWebhookService {

    private static final Logger log = LoggerFactory.getLogger(PaymentWebhookService.class);

    private final TomatoLiveProperties properties;
    private final OrderRepository orderRepository;
    private final PaymentRepository paymentRepository;
    private final PaymentWebhookEventRepository webhookEventRepository;
    private final OrderTrackingEventRepository trackingEventRepository;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate newTxTemplate;

    public PaymentWebhookService(TomatoLiveProperties properties,
                                 OrderRepository orderRepository,
                                 PaymentRepository paymentRepository,
                                 PaymentWebhookEventRepository webhookEventRepository,
                                 OrderTrackingEventRepository trackingEventRepository,
                                 ObjectMapper objectMapper,
                                 PlatformTransactionManager transactionManager) {
        this.properties = properties;
        this.orderRepository = orderRepository;
        this.paymentRepository = paymentRepository;
        this.webhookEventRepository = webhookEventRepository;
        this.trackingEventRepository = trackingEventRepository;
        this.objectMapper = objectMapper;
        this.newTxTemplate = new TransactionTemplate(transactionManager);
        this.newTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public WebhookAckResponse processWebhook(byte[] rawBodyBytes, String signatureHeader) {
        String rawBody = new String(rawBodyBytes, StandardCharsets.UTF_8);
        String payloadHash = HashUtils.sha256Hex(rawBody);

        // 1. Verify HMAC-SHA256 signature and timestamp tolerance before trusting any payload field
        verifySignature(rawBody, signatureHeader);

        // 2. Parse payload
        WebhookPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, WebhookPayload.class);
        } catch (Exception ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_WEBHOOK_PAYLOAD",
                    "Malformed payment webhook JSON payload.");
        }

        if (payload.id() == null || payload.id().isBlank() ||
                payload.type() == null || payload.type().isBlank() ||
                payload.data() == null || payload.data().orderId() == null || payload.data().amount() == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_WEBHOOK_PAYLOAD",
                    "Webhook payload must include id, type, data.order_id, and data.amount.");
        }

        // 3. Replay / duplicate check
        var existingOpt = webhookEventRepository.findByEventId(payload.id());
        if (existingOpt.isPresent()) {
            return handleDuplicateEvent(existingOpt.get(), payloadHash);
        }

        try {
            return newTxTemplate.execute(status -> applyWebhookInTransaction(payload, payloadHash));
        } catch (DataIntegrityViolationException ex) {
            var racedOpt = newTxTemplate.execute(status -> webhookEventRepository.findByEventId(payload.id()));
            if (racedOpt != null && racedOpt.isPresent()) {
                return handleDuplicateEvent(racedOpt.get(), payloadHash);
            }
            throw ex;
        }
    }

    private WebhookAckResponse applyWebhookInTransaction(WebhookPayload payload, String payloadHash) {
        var existingOpt = webhookEventRepository.findByEventId(payload.id());
        if (existingOpt.isPresent()) {
            return handleDuplicateEvent(existingOpt.get(), payloadHash);
        }

        UUID orderId = payload.data().orderId();
        BigDecimal amount = payload.data().amount();

        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Order not found for webhook: " + orderId));

        if (amount.compareTo(order.getTotal()) != 0) {
            saveAuditEvent(payload.id(), payload.type(), orderId, amount, payloadHash, true,
                    "REJECTED", "Amount mismatch: expected " + order.getTotal() + " got " + amount);
            throw new ApiException(HttpStatus.BAD_REQUEST, "PAYMENT_AMOUNT_MISMATCH",
                    "Webhook amount does not match order total.");
        }

        Instant now = Instant.now();
        PaymentEntity payment = paymentRepository.findByOrderId(orderId).orElseGet(() -> {
            PaymentEntity p = new PaymentEntity();
            p.setId(UUID.randomUUID());
            p.setOrderId(orderId);
            p.setAmount(order.getTotal());
            return p;
        });

        if ("payment.succeeded".equalsIgnoreCase(payload.type())) {
            if (order.getPaymentStatus() != PaymentStatus.PAID) {
                order.setPaymentStatus(PaymentStatus.PAID);
                order.setPaidAt(now);
                orderRepository.save(order);

                payment.setStatus(PaymentStatus.PAID);
                payment.setPaidAt(now);
                payment.setProviderReference(payload.id());
                paymentRepository.save(payment);

                OrderTrackingEventEntity te = new OrderTrackingEventEntity();
                te.setId(UUID.randomUUID());
                te.setOrderId(orderId);
                te.setEventType("payment_succeeded");
                te.setStatus(order.getStatus().name());
                te.setMessage("Payment verified via webhook event " + payload.id());
                trackingEventRepository.save(te);
            }
        } else if ("payment.failed".equalsIgnoreCase(payload.type())) {
            if (order.getPaymentStatus() == PaymentStatus.PENDING) {
                order.setPaymentStatus(PaymentStatus.FAILED);
                orderRepository.save(order);
                payment.setStatus(PaymentStatus.FAILED);
                payment.setProviderReference(payload.id());
                paymentRepository.save(payment);
            }
        } else {
            saveAuditEvent(payload.id(), payload.type(), orderId, amount, payloadHash, true,
                    "REJECTED", "Unsupported event type: " + payload.type());
            throw new ApiException(HttpStatus.BAD_REQUEST, "UNSUPPORTED_WEBHOOK_EVENT",
                    "Unsupported webhook event type: " + payload.type());
        }

        saveAuditEvent(payload.id(), payload.type(), orderId, amount, payloadHash, true,
                "PROCESSED", null);

        log.debug("Processed webhook event {} ({}) for order {}", payload.id(), payload.type(), orderId);
        return new WebhookAckResponse(true, payload.id(), "PROCESSED", orderId);
    }

    private WebhookAckResponse handleDuplicateEvent(PaymentWebhookEventEntity existing, String payloadHash) {
        if (!existing.getPayloadHash().equals(payloadHash)) {
            throw new ApiException(HttpStatus.CONFLICT, "WEBHOOK_REPLAY_CONFLICT",
                    "Webhook event ID already processed with a different payload.");
        }
        return new WebhookAckResponse(true, existing.getEventId(), "ALREADY_PROCESSED", existing.getOrderId());
    }

    private void saveAuditEvent(String eventId, String type, UUID orderId, BigDecimal amount,
                                String payloadHash, boolean signatureValid, String status, String error) {
        PaymentWebhookEventEntity entity = new PaymentWebhookEventEntity();
        entity.setId(UUID.randomUUID());
        entity.setEventId(eventId);
        entity.setEventType(type);
        entity.setOrderId(orderId);
        entity.setAmount(amount);
        entity.setPayloadHash(payloadHash);
        entity.setSignatureValid(signatureValid);
        entity.setProcessingStatus(status);
        entity.setErrorMessage(error);
        entity.setProcessedAt(Instant.now());
        webhookEventRepository.save(entity);
    }

    private void verifySignature(String rawBody, String signatureHeader) {
        if (signatureHeader == null || signatureHeader.isBlank()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "MISSING_WEBHOOK_SIGNATURE",
                    "X-Signature header is required.");
        }

        String timestampStr = null;
        String v1Signature = null;
        for (String part : signatureHeader.split(",")) {
            String[] kv = part.trim().split("=", 2);
            if (kv.length == 2) {
                if ("t".equals(kv[0].trim())) {
                    timestampStr = kv[1].trim();
                } else if ("v1".equals(kv[0].trim())) {
                    v1Signature = kv[1].trim();
                }
            }
        }

        if (timestampStr == null || v1Signature == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_WEBHOOK_SIGNATURE",
                    "Malformed X-Signature header. Expected format: t=<unix>,v1=<hex>.");
        }

        long timestampSec;
        try {
            timestampSec = Long.parseLong(timestampStr);
        } catch (NumberFormatException e) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_WEBHOOK_SIGNATURE",
                    "Invalid timestamp in X-Signature header.");
        }

        long nowSec = Instant.now().getEpochSecond();
        long tolerance = properties.getPayment().getWebhookToleranceSeconds();
        if (Math.abs(nowSec - timestampSec) > tolerance) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "EXPIRED_WEBHOOK_SIGNATURE",
                    "Webhook signature timestamp is outside the allowed tolerance window.");
        }

        String signedPayload = timestampStr + "." + rawBody;
        String expectedHex = HashUtils.hmacSha256Hex(properties.getPayment().getWebhookSecret(), signedPayload);
        if (!HashUtils.constantTimeEquals(expectedHex.toLowerCase(), v1Signature.toLowerCase())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_WEBHOOK_SIGNATURE",
                    "Webhook HMAC signature verification failed.");
        }
    }
}
