package com.tomatolive.order.controller;

import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.auth.security.SecurityUtils;
import com.tomatolive.order.dto.OrderDtos.CreateOrderRequest;
import com.tomatolive.order.dto.OrderDtos.OrderResponse;
import com.tomatolive.order.dto.OrderDtos.UpdateOrderStatusRequest;
import com.tomatolive.order.service.OrderService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/orders")
@Tag(name = "Orders", description = "Order creation with idempotency, state machine transitions, and retrieval")
@SecurityRequirement(name = "bearerAuth")
public class OrderController {

    private final OrderService orderService;

    public OrderController(OrderService orderService) {
        this.orderService = orderService;
    }

    @PostMapping
    @Operation(summary = "Create a new food order (requires Idempotency-Key header)")
    public ResponseEntity<OrderResponse> createOrder(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @Valid @RequestBody CreateOrderRequest request) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        OrderService.CreateOrderResult result = orderService.createOrder(request, idempotencyKey, caller);
        return ResponseEntity.status(result.httpStatus()).body(result.response());
    }

    @GetMapping("/{id}")
    @Operation(summary = "Get order details (enforces customer/restaurant/rider ownership or ADMIN)")
    public ResponseEntity<OrderResponse> getOrder(@PathVariable UUID id) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(orderService.getOrder(id, caller));
    }

    @GetMapping
    @Operation(summary = "List orders visible to the authenticated actor")
    public ResponseEntity<Page<OrderResponse>> listOrders(@PageableDefault(size = 20) Pageable pageable) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(orderService.listOrders(caller, pageable));
    }

    @PostMapping("/{id}/status")
    @Operation(summary = "Transition order status along the legal state machine")
    public ResponseEntity<OrderResponse> updateStatus(
            @PathVariable UUID id,
            @Valid @RequestBody UpdateOrderStatusRequest request) {
        AuthenticatedUser caller = SecurityUtils.currentUser();
        return ResponseEntity.ok(orderService.updateOrderStatus(id, request, caller));
    }
}
