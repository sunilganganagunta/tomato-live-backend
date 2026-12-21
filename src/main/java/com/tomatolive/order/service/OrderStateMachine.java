package com.tomatolive.order.service;

import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.domain.PaymentStatus;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/**
 * Enforces legal order state transitions, role ownership, and payment preconditions.
 *
 * Forward pipeline: PLACED -> ACCEPTED -> READY -> PICKED_UP -> DELIVERED
 * Cancellation:
 * - CUSTOMER: PLACED, ACCEPTED
 * - RESTAURANT: PLACED, ACCEPTED, READY
 * - ADMIN: PLACED, ACCEPTED, READY, PICKED_UP
 * - DELIVERED & CANCELLED are terminal states.
 */
@Component
public class OrderStateMachine {

    private static final Map<OrderStatus, Set<OrderStatus>> ALLOWED_TRANSITIONS = Map.of(
            OrderStatus.PLACED, Set.of(OrderStatus.ACCEPTED, OrderStatus.CANCELLED),
            OrderStatus.ACCEPTED, Set.of(OrderStatus.READY, OrderStatus.CANCELLED),
            OrderStatus.READY, Set.of(OrderStatus.PICKED_UP, OrderStatus.CANCELLED),
            OrderStatus.PICKED_UP, Set.of(OrderStatus.DELIVERED, OrderStatus.CANCELLED),
            OrderStatus.DELIVERED, Set.of(),
            OrderStatus.CANCELLED, Set.of()
    );

    public void validateTransition(OrderEntity order, OrderStatus targetStatus, AuthenticatedUser caller) {
        OrderStatus current = order.getStatus();

        if (current == targetStatus) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Order is already in status " + current + ".");
        }

        if (!ALLOWED_TRANSITIONS.getOrDefault(current, Set.of()).contains(targetStatus)) {
            throw new ApiException(HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Transition from " + current + " to " + targetStatus + " is not allowed.");
        }

        if (targetStatus == OrderStatus.CANCELLED) {
            validateCancellationAuthorization(order, caller);
            return;
        }

        switch (targetStatus) {
            case ACCEPTED -> {
                requireRestaurantOrAdmin(order, caller);
                if (order.getPaymentStatus() != PaymentStatus.PAID) {
                    throw new ApiException(HttpStatus.CONFLICT, "PAYMENT_REQUIRED",
                            "Order cannot be accepted before payment succeeds.");
                }
            }
            case READY -> requireRestaurantOrAdmin(order, caller);
            case PICKED_UP, DELIVERED -> {
                requireAssignedRiderOrAdmin(order, caller);
                if (order.getAssignedRiderId() == null) {
                    throw new ApiException(HttpStatus.CONFLICT, "RIDER_NOT_ASSIGNED",
                            "Order cannot move to " + targetStatus + " without an assigned rider.");
                }
            }
            default -> throw new ApiException(HttpStatus.CONFLICT, "INVALID_ORDER_STATE",
                    "Unsupported target status: " + targetStatus);
        }
    }

    private void validateCancellationAuthorization(OrderEntity order, AuthenticatedUser caller) {
        OrderStatus current = order.getStatus();
        switch (caller.getRole()) {
            case CUSTOMER -> {
                if (!order.getCustomerId().equals(caller.getActorId())) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not own this order.");
                }
                if (current != OrderStatus.PLACED && current != OrderStatus.ACCEPTED) {
                    throw new ApiException(HttpStatus.CONFLICT, "CANCELLATION_NOT_ALLOWED",
                            "Customer can only cancel orders in PLACED or ACCEPTED status.");
                }
            }
            case RESTAURANT -> {
                if (!order.getRestaurantId().equals(caller.getActorId())) {
                    throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Order belongs to another restaurant.");
                }
                if (current != OrderStatus.PLACED && current != OrderStatus.ACCEPTED && current != OrderStatus.READY) {
                    throw new ApiException(HttpStatus.CONFLICT, "CANCELLATION_NOT_ALLOWED",
                            "Restaurant cannot cancel an order after pickup.");
                }
            }
            case ADMIN -> {
                // Admin can cancel any non-terminal order
            }
            case RIDER -> throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Riders are not permitted to cancel orders.");
        }
    }

    private void requireRestaurantOrAdmin(OrderEntity order, AuthenticatedUser caller) {
        if (caller.getRole() == RoleName.ADMIN) {
            return;
        }
        if (caller.getRole() != RoleName.RESTAURANT || !order.getRestaurantId().equals(caller.getActorId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Only the owning restaurant or an admin can perform this transition.");
        }
    }

    private void requireAssignedRiderOrAdmin(OrderEntity order, AuthenticatedUser caller) {
        if (caller.getRole() == RoleName.ADMIN) {
            return;
        }
        if (caller.getRole() != RoleName.RIDER ||
                order.getAssignedRiderId() == null ||
                !order.getAssignedRiderId().equals(caller.getActorId())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "Only the assigned rider or an admin can update delivery status.");
        }
    }
}
