package com.tomatolive.dispatch.service;

import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.*;
import com.tomatolive.dispatch.dto.DispatchDtos.OfferActionResponse;
import com.tomatolive.dispatch.dto.DispatchDtos.RiderOfferItem;
import com.tomatolive.dispatch.dto.DispatchDtos.RiderOffersResponse;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.dto.OrderDtos.OrderStatusChangedEvent;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.tracking.domain.OrderTrackingEventEntity;
import com.tomatolive.tracking.repository.OrderTrackingEventRepository;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Handles rider offer listing, atomic acceptance (with row locks + capacity reservation),
 * rejection, and expired-offer race resolution.
 */
@Service
public class OfferManagementService {

    public static class OfferExpiredException extends ApiException {
        public OfferExpiredException(String message) {
            super(HttpStatus.CONFLICT, "OFFER_EXPIRED", message);
        }
    }

    private final RiderOfferRepository riderOfferRepository;
    private final OrderRepository orderRepository;
    private final RiderRepository riderRepository;
    private final RiderAssignmentRepository riderAssignmentRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchQueuePublisher queuePublisher;
    private final OrderTrackingEventRepository trackingEventRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final TomatoLiveProperties properties;

    public OfferManagementService(RiderOfferRepository riderOfferRepository,
                                  OrderRepository orderRepository,
                                  RiderRepository riderRepository,
                                  RiderAssignmentRepository riderAssignmentRepository,
                                  DispatchJobRepository dispatchJobRepository,
                                  DispatchQueuePublisher queuePublisher,
                                  OrderTrackingEventRepository trackingEventRepository,
                                  ApplicationEventPublisher eventPublisher,
                                  TomatoLiveProperties properties) {
        this.riderOfferRepository = riderOfferRepository;
        this.orderRepository = orderRepository;
        this.riderRepository = riderRepository;
        this.riderAssignmentRepository = riderAssignmentRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.queuePublisher = queuePublisher;
        this.trackingEventRepository = trackingEventRepository;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public RiderOffersResponse getOffersForRider(UUID riderId, AuthenticatedUser caller) {
        verifyRiderOwnership(riderId, caller);
        Instant now = Instant.now();
        List<RiderOfferItem> items = riderOfferRepository
                .findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtDesc(riderId, OfferStatus.PENDING, now)
                .stream()
                .map(o -> new RiderOfferItem(o.getId(), o.getOrderId(), o.getExpiresAt(), o.getDistanceKm()))
                .toList();
        return new RiderOffersResponse(items);
    }

    @Transactional(noRollbackFor = OfferExpiredException.class)
    public OfferActionResponse acceptOffer(UUID riderId, UUID offerId, AuthenticatedUser caller) {
        verifyRiderOwnership(riderId, caller);
        Instant now = Instant.now();

        // 1. Lock the offer row (serializes against OfferTimeoutWorker and concurrent accept calls)
        RiderOfferEntity offer = riderOfferRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND",
                        "Offer not found: " + offerId));

        if (!offer.getRiderId().equals(riderId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "This offer belongs to a different rider.");
        }

        if (offer.getStatus() == OfferStatus.EXPIRED ||
                (offer.getStatus() == OfferStatus.PENDING && !offer.getExpiresAt().isAfter(now))) {
            if (offer.getStatus() == OfferStatus.PENDING) {
                offer.setStatus(OfferStatus.EXPIRED);
                offer.setRespondedAt(now);
                riderOfferRepository.save(offer);
                dispatchJobRepository.findByOrderIdForUpdate(offer.getOrderId()).ifPresent(job -> {
                    if (job.getStatus() == DispatchJobStatus.OFFER_SENT) {
                        job.setStatus(DispatchJobStatus.QUEUED);
                        job.setNextRetryAt(now);
                        dispatchJobRepository.save(job);
                    }
                });
                queuePublisher.publishOrderReady(offer.getOrderId());
            }
            throw new OfferExpiredException("Offer has expired and can no longer be accepted.");
        }

        if (offer.getStatus() != OfferStatus.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "OFFER_NOT_PENDING",
                    "Offer is in status " + offer.getStatus() + " and cannot be accepted.");
        }

        // 2. Lock the order row
        OrderEntity order = orderRepository.findByIdForUpdate(offer.getOrderId())
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "ORDER_NOT_FOUND",
                        "Order not found for offer."));

        if (order.getStatus() != OrderStatus.READY) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_NOT_READY",
                    "Order is in status " + order.getStatus() + " and cannot be assigned.");
        }

        if (order.getAssignedRiderId() != null ||
                riderAssignmentRepository.findByOrderIdAndActiveTrue(order.getId()).isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_ASSIGNED",
                    "Order has already been assigned to another rider.");
        }

        // 3. Lock the rider row and verify online status + reserve capacity atomically
        RiderEntity rider = riderRepository.findByIdForUpdate(riderId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "RIDER_NOT_FOUND",
                        "Rider not found: " + riderId));

        Instant offlineCutoff = now.minusSeconds(properties.getDispatch().getRiderOfflineThresholdSeconds());
        if (!rider.isOnline() || rider.getLastSeenAt() == null || rider.getLastSeenAt().isBefore(offlineCutoff)) {
            throw new ApiException(HttpStatus.CONFLICT, "RIDER_OFFLINE",
                    "Rider is offline and cannot accept offers.");
        }

        int reserved = riderRepository.tryReserveCapacity(riderId, now);
        if (reserved == 0) {
            throw new ApiException(HttpStatus.CONFLICT, "RIDER_CAPACITY_EXCEEDED",
                    "Rider has reached maximum concurrent order capacity (" + rider.getCapacity() + ").");
        }

        // 4. Create active assignment (enforced unique per order by uq_active_assignment_per_order)
        try {
            RiderAssignmentEntity assignment = new RiderAssignmentEntity();
            assignment.setId(UUID.randomUUID());
            assignment.setOrderId(order.getId());
            assignment.setRiderId(riderId);
            assignment.setActive(true);
            assignment.setAssignedAt(now);
            riderAssignmentRepository.saveAndFlush(assignment);
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(HttpStatus.CONFLICT, "ORDER_ALREADY_ASSIGNED",
                    "Order was concurrently assigned to another rider.");
        }

        // 5. Update offer, order, and dispatch job
        offer.setStatus(OfferStatus.ACCEPTED);
        offer.setRespondedAt(now);
        riderOfferRepository.save(offer);

        order.setAssignedRiderId(riderId);
        orderRepository.save(order);

        dispatchJobRepository.findByOrderIdForUpdate(order.getId()).ifPresent(job -> {
            job.setStatus(DispatchJobStatus.ASSIGNED);
            dispatchJobRepository.save(job);
        });

        OrderTrackingEventEntity trackingEvent = new OrderTrackingEventEntity();
        trackingEvent.setId(UUID.randomUUID());
        trackingEvent.setOrderId(order.getId());
        trackingEvent.setEventType("rider_assigned");
        trackingEvent.setStatus(order.getStatus().name());
        trackingEvent.setMessage("Rider " + riderId + " accepted the delivery offer.");
        trackingEvent.setLat(rider.getCurrentLat());
        trackingEvent.setLng(rider.getCurrentLng());
        trackingEventRepository.save(trackingEvent);

        eventPublisher.publishEvent(new OrderStatusChangedEvent(
                order.getId(), order.getStatus(), order.getStatus(),
                "Rider assigned to order.", now));

        return new OfferActionResponse(offer.getId(), order.getId(), riderId, OfferStatus.ACCEPTED.name(), now);
    }

    @Transactional
    public OfferActionResponse rejectOffer(UUID riderId, UUID offerId, AuthenticatedUser caller) {
        verifyRiderOwnership(riderId, caller);
        Instant now = Instant.now();

        RiderOfferEntity offer = riderOfferRepository.findByIdForUpdate(offerId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "OFFER_NOT_FOUND",
                        "Offer not found: " + offerId));

        if (!offer.getRiderId().equals(riderId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "This offer belongs to a different rider.");
        }

        if (offer.getStatus() != OfferStatus.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "OFFER_NOT_PENDING",
                    "Offer is already in status " + offer.getStatus() + ".");
        }

        offer.setStatus(OfferStatus.REJECTED);
        offer.setRespondedAt(now);
        riderOfferRepository.save(offer);

        dispatchJobRepository.findByOrderIdForUpdate(offer.getOrderId()).ifPresent(job -> {
            job.setStatus(DispatchJobStatus.QUEUED);
            job.setNextRetryAt(now);
            dispatchJobRepository.save(job);
        });

        queuePublisher.publishOrderReady(offer.getOrderId());

        return new OfferActionResponse(offer.getId(), offer.getOrderId(), riderId, OfferStatus.REJECTED.name(), now);
    }

    private void verifyRiderOwnership(UUID riderId, AuthenticatedUser caller) {
        if (caller.getRole() == RoleName.ADMIN) {
            return;
        }
        if (caller.getRole() != RoleName.RIDER || !caller.getActorId().equals(riderId)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN",
                    "You can only access or act on offers belonging to your own rider account.");
        }
    }
}
