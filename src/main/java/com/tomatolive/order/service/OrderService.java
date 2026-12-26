package com.tomatolive.order.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.common.util.GeoUtils;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.customer.repository.CustomerRepository;
import com.tomatolive.dispatch.domain.DispatchJobEntity;
import com.tomatolive.dispatch.domain.DispatchJobStatus;
import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.order.domain.IdempotencyRecordEntity;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderItemEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.domain.PaymentStatus;
import com.tomatolive.order.dto.OrderDtos.*;
import com.tomatolive.order.repository.IdempotencyRecordRepository;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.payment.domain.PaymentEntity;
import com.tomatolive.payment.repository.PaymentRepository;
import com.tomatolive.restaurant.domain.MenuItemEntity;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.repository.MenuItemRepository;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.tracking.domain.OrderTrackingEventEntity;
import com.tomatolive.tracking.repository.OrderTrackingEventRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final IdempotencyRecordRepository idempotencyRecordRepository;
    private final RestaurantRepository restaurantRepository;
    private final MenuItemRepository menuItemRepository;
    private final OrderPricingService orderPricingService;
    private final CustomerRepository customerRepository;
    private final PaymentRepository paymentRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final RiderOfferRepository riderOfferRepository;
    private final RiderAssignmentRepository riderAssignmentRepository;
    private final RiderRepository riderRepository;
    private final OrderTrackingEventRepository trackingEventRepository;
    private final OrderStateMachine stateMachine;
    private final ApplicationEventPublisher eventPublisher;
    private final ObjectMapper objectMapper;
    private final TransactionTemplate newTxTemplate;

    public OrderService(OrderRepository orderRepository,
                        IdempotencyRecordRepository idempotencyRecordRepository,
                        RestaurantRepository restaurantRepository,
    MenuItemRepository menuItemRepository,
    OrderPricingService orderPricingService,
                        CustomerRepository customerRepository,
                        PaymentRepository paymentRepository,
                        DispatchJobRepository dispatchJobRepository,
                        RiderOfferRepository riderOfferRepository,
                        RiderAssignmentRepository riderAssignmentRepository,
                        RiderRepository riderRepository,
                        OrderTrackingEventRepository trackingEventRepository,
                        OrderStateMachine stateMachine,
                        ApplicationEventPublisher eventPublisher,
                        ObjectMapper objectMapper,
                        PlatformTransactionManager transactionManager) {
        this.orderRepository = orderRepository;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
        this.restaurantRepository = restaurantRepository;
        this.menuItemRepository = menuItemRepository;
        this.orderPricingService = orderPricingService;
        this.customerRepository = customerRepository;
        this.paymentRepository = paymentRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.riderOfferRepository = riderOfferRepository;
        this.riderAssignmentRepository = riderAssignmentRepository;
        this.riderRepository = riderRepository;
        this.trackingEventRepository = trackingEventRepository;
        this.stateMachine = stateMachine;
        this.eventPublisher = eventPublisher;
        this.objectMapper = objectMapper;
        this.newTxTemplate = new TransactionTemplate(transactionManager);
        this.newTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record CreateOrderResult(OrderResponse response, int httpStatus) {}

    public CreateOrderResult createOrder(CreateOrderRequest request,
                                         String idempotencyKey,
                                         AuthenticatedUser caller) {
        if (caller.getRole() != RoleName.CUSTOMER) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Only authenticated customers can place orders.");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "MISSING_IDEMPOTENCY_KEY",
                    "Idempotency-Key header is required.");
        }
        GeoUtils.validateCoordinates(request.deliveryLat(), request.deliveryLng());

        String normalizedKey = idempotencyKey.trim();
        String requestHash = computeRequestHash(request);
        UUID customerId = caller.getActorId();

        // Fast-path idempotency check
        var existingOpt = idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(customerId, normalizedKey);
        if (existingOpt.isPresent()) {
            return handleExistingIdempotencyRecord(existingOpt.get(), requestHash);
        }

        try {
            return newTxTemplate.execute(status -> persistNewOrderWithIdempotency(
                    customerId, normalizedKey, requestHash, request));
        } catch (DataIntegrityViolationException ex) {
            // Handle concurrent duplicate request race safely
            var racedOpt = newTxTemplate.execute(status ->
                    idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(customerId, normalizedKey));
            if (racedOpt != null && racedOpt.isPresent()) {
                return handleExistingIdempotencyRecord(racedOpt.get(), requestHash);
            }
            throw ex;
        }
    }

    private CreateOrderResult persistNewOrderWithIdempotency(UUID customerId,
                                                             String idempotencyKey,
                                                             String requestHash,
                                                             CreateOrderRequest request) {
        // Re-check inside new TX
        var existingOpt = idempotencyRecordRepository.findByCustomerIdAndIdempotencyKey(customerId, idempotencyKey);
        if (existingOpt.isPresent()) {
            return handleExistingIdempotencyRecord(existingOpt.get(), requestHash);
        }

        if (!customerRepository.existsById(customerId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CUSTOMER_NOT_FOUND", "Customer profile not found.");
        }

        RestaurantEntity restaurant = restaurantRepository.findById(request.restaurantId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RESTAURANT_NOT_FOUND",
                        "Restaurant not found: " + request.restaurantId()));
        if (!restaurant.isOpen()) {
            throw new ApiException(HttpStatus.CONFLICT, "RESTAURANT_CLOSED", "Restaurant is currently closed.");
        }

        OrderEntity order = new OrderEntity();
        order.setId(UUID.randomUUID());
        order.setCustomerId(customerId);
        order.setRestaurantId(restaurant.getId());
        order.setStatus(OrderStatus.PLACED);
        order.setPaymentStatus(PaymentStatus.PENDING);
        order.setDeliveryLat(request.deliveryLat());
        order.setDeliveryLng(request.deliveryLng());
        order.setDeliveryAddress(request.deliveryAddress());
        order.setEstimatedPrepMinutes(request.estimatedPrepMinutes() != null ? request.estimatedPrepMinutes() : 15);
        order.setIdempotencyKey(idempotencyKey);

        Set<UUID> requestedMenuItemIds = request.items().stream()
                .map(OrderItemRequest::menuItemId)
                .collect(Collectors.toSet());
        List<MenuItemEntity> availableItems = menuItemRepository
                .findByRestaurantIdAndIdInAndAvailableTrue(restaurant.getId(), requestedMenuItemIds);
        Map<UUID, MenuItemEntity> itemsById = availableItems.stream()
                .collect(Collectors.toMap(MenuItemEntity::getId, Function.identity()));
        if (itemsById.size() != requestedMenuItemIds.size()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_MENU_ITEMS",
                    "One or more menu items are unavailable or do not belong to the selected restaurant.");
        }

        BigDecimal subtotal = BigDecimal.ZERO;
        for (OrderItemRequest itemReq : request.items()) {
            MenuItemEntity menuItem = itemsById.get(itemReq.menuItemId());
            BigDecimal unitPrice = menuItem.getPrice();
            BigDecimal lineTotal;
            try {
                lineTotal = OrderPricingService.normalize(
                        unitPrice.multiply(BigDecimal.valueOf(itemReq.quantity())));
                subtotal = OrderPricingService.normalize(subtotal.add(lineTotal));
            } catch (IllegalArgumentException ex) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "ORDER_AMOUNT_TOO_LARGE",
                        "Order amount exceeds the supported range.");
            }

            OrderItemEntity item = new OrderItemEntity();
            item.setId(UUID.randomUUID());
            item.setMenuItemId(menuItem.getId());
            item.setItemName(menuItem.getName());
            item.setQuantity(itemReq.quantity());
            item.setUnitPrice(unitPrice);
            item.setLineTotal(lineTotal);
            order.addItem(item);
        }

        OrderPricingService.PriceBreakdown pricing;
        try {
            pricing = orderPricingService.calculate(subtotal);
        } catch (IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "ORDER_AMOUNT_TOO_LARGE",
                    "Order amount exceeds the supported range.");
        }
        order.setSubtotal(pricing.subtotal());
        order.setTaxAmount(pricing.taxAmount());
        order.setDeliveryFee(pricing.deliveryFee());
        order.setTotal(pricing.total());
        orderRepository.save(order);

        PaymentEntity payment = new PaymentEntity();
        payment.setId(UUID.randomUUID());
        payment.setOrderId(order.getId());
        payment.setAmount(pricing.total());
        payment.setStatus(PaymentStatus.PENDING);
        paymentRepository.save(payment);

        recordTrackingEvent(order.getId(), "order_status", OrderStatus.PLACED.name(),
                "Order placed; awaiting payment confirmation.");

        OrderResponse response = toResponse(order);

        IdempotencyRecordEntity record = new IdempotencyRecordEntity();
        record.setId(UUID.randomUUID());
        record.setCustomerId(customerId);
        record.setIdempotencyKey(idempotencyKey);
        record.setRequestHash(requestHash);
        record.setOrderId(order.getId());
        record.setResponseStatus(HttpStatus.CREATED.value());
        record.setResponseBody(serializeResponse(response));
        idempotencyRecordRepository.save(record);

        return new CreateOrderResult(response, HttpStatus.CREATED.value());
    }

    private CreateOrderResult handleExistingIdempotencyRecord(IdempotencyRecordEntity record, String requestHash) {
        if (!record.getRequestHash().equals(requestHash)) {
            throw new ApiException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT",
                    "Idempotency-Key was already used with a different request payload.");
        }
        try {
            OrderResponse cached = objectMapper.readValue(record.getResponseBody(), OrderResponse.class);
            return new CreateOrderResult(cached, record.getResponseStatus());
        } catch (JsonProcessingException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "SERIALIZATION_ERROR",
                    "Failed to deserialize cached idempotent response.");
        }
    }

    @Transactional
    public OrderResponse updateOrderStatus(UUID orderId,
                                           UpdateOrderStatusRequest request,
                                           AuthenticatedUser caller) {
        OrderEntity order = orderRepository.findByIdForUpdate(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Order not found: " + orderId));

        OrderStatus previousStatus = order.getStatus();
        OrderStatus targetStatus = request.status();

        stateMachine.validateTransition(order, targetStatus, caller);

        Instant now = Instant.now();
        order.setStatus(targetStatus);
        switch (targetStatus) {
            case ACCEPTED -> order.setAcceptedAt(now);
            case READY -> {
                order.setReadyAt(now);
                createOrResetDispatchJob(orderId);
            }
            case PICKED_UP -> order.setPickedUpAt(now);
            case DELIVERED -> {
                order.setDeliveredAt(now);
                releaseActiveAssignment(orderId, "ORDER_DELIVERED", now);
            }
            case CANCELLED -> {
                order.setCancelledAt(now);
                order.setCancellationReason(request.reason());
                handleCancellationCleanup(orderId, now);
            }
            default -> {}
        }

        orderRepository.save(order);

        recordTrackingEvent(orderId, "order_status", targetStatus.name(),
                "Order transitioned from " + previousStatus + " to " + targetStatus + ".");

        // Publish AFTER_COMMIT events for live SSE tracking and async Redis Stream dispatch
        eventPublisher.publishEvent(new OrderStatusChangedEvent(
                orderId, previousStatus, targetStatus,
                "Order status changed to " + targetStatus, now));

        if (targetStatus == OrderStatus.READY) {
            eventPublisher.publishEvent(new OrderReadyEvent(orderId));
        }

        return toResponse(order);
    }

    @Transactional(readOnly = true)
    public OrderResponse getOrder(UUID orderId, AuthenticatedUser caller) {
        OrderEntity order = orderRepository.findById(orderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Order not found: " + orderId));
        verifyReadAccess(order, caller);
        return toResponse(order);
    }

    @Transactional(readOnly = true)
    public Page<OrderResponse> listOrders(AuthenticatedUser caller, Pageable pageable) {
        return switch (caller.getRole()) {
            case ADMIN -> orderRepository.findAll(pageable).map(this::toResponse);
            case CUSTOMER -> orderRepository.findByCustomerIdOrderByCreatedAtDesc(caller.getActorId(), pageable)
                    .map(this::toResponse);
            case RESTAURANT -> orderRepository.findByRestaurantIdOrderByCreatedAtDesc(caller.getActorId(), pageable)
                    .map(this::toResponse);
            case RIDER -> orderRepository.findByAssignedRiderIdOrderByCreatedAtDesc(caller.getActorId(), pageable)
                    .map(this::toResponse);
        };
    }

    public void verifyReadAccess(OrderEntity order, AuthenticatedUser caller) {
        switch (caller.getRole()) {
            case ADMIN -> {}
            case CUSTOMER -> {
                if (!order.getCustomerId().equals(caller.getActorId())) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not own this order.");
                }
            }
            case RESTAURANT -> {
                if (!order.getRestaurantId().equals(caller.getActorId())) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Order belongs to another restaurant.");
                }
            }
            case RIDER -> {
                boolean isAssigned = caller.getActorId().equals(order.getAssignedRiderId());
                if (!isAssigned) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Order is not assigned to you.");
                }
            }
        }
    }

    private void createOrResetDispatchJob(UUID orderId) {
        DispatchJobEntity job = dispatchJobRepository.findByOrderIdForUpdate(orderId).orElseGet(() -> {
            DispatchJobEntity j = new DispatchJobEntity();
            j.setId(UUID.randomUUID());
            j.setOrderId(orderId);
            return j;
        });
        job.setStatus(DispatchJobStatus.QUEUED);
        job.setNextRetryAt(null);
        job.setLastError(null);
        dispatchJobRepository.save(job);
    }

    private void handleCancellationCleanup(UUID orderId, Instant now) {
        dispatchJobRepository.findByOrderIdForUpdate(orderId).ifPresent(job -> {
            job.setStatus(DispatchJobStatus.CANCELLED);
            dispatchJobRepository.save(job);
        });

        List<RiderOfferEntity> pendingOffers =
                riderOfferRepository.findByOrderIdAndStatusForUpdate(orderId, OfferStatus.PENDING);
        for (RiderOfferEntity offer : pendingOffers) {
            offer.setStatus(OfferStatus.SUPERSEDED);
            offer.setRespondedAt(now);
            riderOfferRepository.save(offer);
        }

        releaseActiveAssignment(orderId, "ORDER_CANCELLED", now);
    }

    private void releaseActiveAssignment(UUID orderId, String reason, Instant now) {
        riderAssignmentRepository.findByOrderIdAndActiveTrue(orderId).ifPresent(assignment -> {
            assignment.setActive(false);
            assignment.setReleasedAt(now);
            assignment.setReleaseReason(reason);
            riderAssignmentRepository.save(assignment);
            riderRepository.releaseCapacity(assignment.getRiderId(), now);
        });
    }

    private void recordTrackingEvent(UUID orderId, String type, String status, String message) {
        OrderTrackingEventEntity event = new OrderTrackingEventEntity();
        event.setId(UUID.randomUUID());
        event.setOrderId(orderId);
        event.setEventType(type);
        event.setStatus(status);
        event.setMessage(message);
        trackingEventRepository.save(event);
    }

    private String computeRequestHash(CreateOrderRequest request) {
        try {
            return HashUtils.sha256Hex(objectMapper.writeValueAsString(request));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to hash request payload", e);
        }
    }

    private String serializeResponse(OrderResponse response) {
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize order response", e);
        }
    }

    public OrderResponse toResponse(OrderEntity order) {
        List<OrderItemResponse> itemResponses = order.getItems().stream()
                .map(i -> new OrderItemResponse(i.getId(), i.getMenuItemId(), i.getItemName(),
                        i.getQuantity(), i.getUnitPrice(), i.getLineTotal()))
                .toList();
        return new OrderResponse(
                order.getId(),
                order.getStatus(),
                order.getSubtotal(),
                order.getTaxAmount(),
                order.getDeliveryFee(),
                order.getTotal(),
                order.getPaymentStatus(),
                order.getCustomerId(),
                order.getRestaurantId(),
                order.getAssignedRiderId(),
                order.getDeliveryLat(),
                order.getDeliveryLng(),
                order.getDeliveryAddress(),
                itemResponses,
                order.getCreatedAt(),
                order.getPaidAt(),
                order.getAcceptedAt(),
                order.getReadyAt(),
                order.getPickedUpAt(),
                order.getDeliveredAt(),
                order.getCancelledAt()
        );
    }
}
