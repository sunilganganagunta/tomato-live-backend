package com.tomatolive.dispatch.service;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.*;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.dto.RiderDtos.NearbyRiderCandidate;
import com.tomatolive.rider.repository.RiderRepository;
import com.tomatolive.rider.service.RiderGeoService;
import com.tomatolive.tracking.repository.OrderTrackingEventRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class DispatchEngineServicePruningTest {

    @Mock private OrderRepository orderRepository;
    @Mock private RestaurantRepository restaurantRepository;
    @Mock private RiderRepository riderRepository;
    @Mock private RiderGeoService riderGeoService;
    @Mock private DispatchJobRepository dispatchJobRepository;
    @Mock private RiderOfferRepository riderOfferRepository;
    @Mock private RiderAssignmentRepository riderAssignmentRepository;
    @Mock private OrderTrackingEventRepository trackingEventRepository;

    private TomatoLiveProperties properties;
    private DispatchEngineService service;

    @BeforeEach
    void setUp() {
        properties = new TomatoLiveProperties();
        service = new DispatchEngineService(
                orderRepository, restaurantRepository, riderRepository, riderGeoService,
                dispatchJobRepository, riderOfferRepository, riderAssignmentRepository,
                trackingEventRepository, properties);
    }

    @Test
    void stopsScanningAndSkipsBatchQueriesWhenCloserIdleRiderAlreadyBeatsRemainingDistance() {
        UUID orderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        OrderEntity order = readyOrder(orderId, restId, 12.9750, 77.5950);
        RestaurantEntity rest = restaurant(restId, 12.9716, 77.5946);

        UUID nearIdleId = UUID.randomUUID();
        UUID farBusy1Id = UUID.randomUUID();
        UUID farBusy2Id = UUID.randomUUID();

        RiderEntity nearIdle = onlineRider(nearIdleId, 0, 2);
        RiderEntity farBusy1 = onlineRider(farBusy1Id, 1, 2);
        RiderEntity farBusy2 = onlineRider(farBusy2Id, 1, 2);

        stubCommonOrderLookup(orderId, restId, order, rest,
                List.of(
                        new NearbyRiderCandidate(nearIdleId, 0.2),
                        new NearbyRiderCandidate(farBusy1Id, 0.8),
                        new NearbyRiderCandidate(farBusy2Id, 2.5)
                ),
                List.of(nearIdle, farBusy1, farBusy2),
                Collections.emptyList(),
                0L, 3L);

        service.processOrderDispatch(orderId);

        ArgumentCaptor<RiderOfferEntity> offerCaptor = ArgumentCaptor.forClass(RiderOfferEntity.class);
        verify(riderOfferRepository).save(offerCaptor.capture());
        assertThat(offerCaptor.getValue().getRiderId()).isEqualTo(nearIdleId);
        // Must not issue N+1 batch compatibility queries for busy riders after closer idle rider wins
        verify(riderAssignmentRepository, never()).findByRiderIdAndActiveTrue(any());
    }

    @Test
    void evaluatesCompatibleBusyRiderWhenCloserRiderIsPenalizedUnderSurge() {
        UUID orderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        OrderEntity order = readyOrder(orderId, restId, 12.9720, 77.5950);
        RestaurantEntity rest = restaurant(restId, 12.9716, 77.5946);

        UUID penalizedIdleId = UUID.randomUUID();
        UUID compatibleBusyId = UUID.randomUUID();

        RiderEntity penalizedIdle = onlineRider(penalizedIdleId, 0, 2);
        RiderEntity compatibleBusy = onlineRider(compatibleBusyId, 1, 2);

        // penalizedIdle has 1 pending offer -> score 0.3 + 5.0 = 5.3; compatibleBusy has active=1 under surge -> 1.0 + 0.25 = 1.25
        stubCommonOrderLookup(orderId, restId, order, rest,
                List.of(
                        new NearbyRiderCandidate(penalizedIdleId, 0.3),
                        new NearbyRiderCandidate(compatibleBusyId, 1.0)
                ),
                List.of(penalizedIdle, compatibleBusy),
                List.<Object[]>of(new Object[]{penalizedIdleId, 1L}),
                20L, 2L);

        UUID activeOrderId = UUID.randomUUID();
        OrderEntity activeOrder = readyOrder(activeOrderId, restId, 12.9725, 77.5955);
        RiderAssignmentEntity activeAssignment = new RiderAssignmentEntity();
        activeAssignment.setId(UUID.randomUUID());
        activeAssignment.setOrderId(activeOrderId);
        activeAssignment.setRiderId(compatibleBusyId);
        activeAssignment.setActive(true);

        when(riderAssignmentRepository.findByRiderIdAndActiveTrue(compatibleBusyId))
                .thenReturn(List.of(activeAssignment));
        when(orderRepository.findById(activeOrderId)).thenReturn(Optional.of(activeOrder));
        when(restaurantRepository.findById(restId)).thenReturn(Optional.of(rest));

        service.processOrderDispatch(orderId);

        ArgumentCaptor<RiderOfferEntity> offerCaptor = ArgumentCaptor.forClass(RiderOfferEntity.class);
        verify(riderOfferRepository).save(offerCaptor.capture());
        assertThat(offerCaptor.getValue().getRiderId()).isEqualTo(compatibleBusyId);
        verify(riderAssignmentRepository).findByRiderIdAndActiveTrue(compatibleBusyId);
    }

    @Test
    void stillSelectsBestRiderWhenCandidateListIsUnsorted() {
        UUID orderId = UUID.randomUUID();
        UUID restId = UUID.randomUUID();
        OrderEntity order = readyOrder(orderId, restId, 12.9750, 77.5950);
        RestaurantEntity rest = restaurant(restId, 12.9716, 77.5946);

        UUID fartherId = UUID.randomUUID();
        UUID closerId = UUID.randomUUID();

        stubCommonOrderLookup(orderId, restId, order, rest,
                List.of(
                        new NearbyRiderCandidate(fartherId, 3.0),
                        new NearbyRiderCandidate(closerId, 0.4)
                ),
                List.of(onlineRider(fartherId, 0, 2), onlineRider(closerId, 0, 2)),
                Collections.emptyList(),
                0L, 2L);

        service.processOrderDispatch(orderId);

        ArgumentCaptor<RiderOfferEntity> offerCaptor = ArgumentCaptor.forClass(RiderOfferEntity.class);
        verify(riderOfferRepository).save(offerCaptor.capture());
        assertThat(offerCaptor.getValue().getRiderId()).isEqualTo(closerId);
    }

    private void stubCommonOrderLookup(UUID orderId, UUID restId, OrderEntity order, RestaurantEntity rest,
                                       List<NearbyRiderCandidate> nearby, List<RiderEntity> riders,
                                       List<Object[]> pendingCounts, long activeDemand, long availableRiders) {
        DispatchJobEntity job = new DispatchJobEntity();
        job.setId(UUID.randomUUID());
        job.setOrderId(orderId);
        job.setStatus(DispatchJobStatus.QUEUED);

        when(orderRepository.findByIdForUpdate(orderId)).thenReturn(Optional.of(order));
        when(dispatchJobRepository.findByOrderIdForUpdate(orderId)).thenReturn(Optional.of(job));
        when(riderAssignmentRepository.findByOrderIdAndActiveTrue(orderId)).thenReturn(Optional.empty());
        when(riderOfferRepository.existsByOrderIdAndStatus(orderId, OfferStatus.PENDING)).thenReturn(false);
        when(restaurantRepository.findById(restId)).thenReturn(Optional.of(rest));
        when(riderGeoService.findNearestRiders(eq(rest.getLat()), eq(rest.getLng()), anyDouble())).thenReturn(nearby);
        when(riderOfferRepository.findExcludedRiderIdsForOrder(orderId)).thenReturn(Collections.emptyList());
        when(riderRepository.findAllById(any())).thenReturn(riders);
        when(riderOfferRepository.countActivePendingOffersByRider(any(), any())).thenReturn(pendingCounts);
        when(orderRepository.countByStatusIn(any())).thenReturn(activeDemand);
        when(riderRepository.countAvailableOnlineRiders(any())).thenReturn(availableRiders);
    }

    private static OrderEntity readyOrder(UUID orderId, UUID restId, double lat, double lng) {
        OrderEntity o = new OrderEntity();
        o.setId(orderId);
        o.setRestaurantId(restId);
        o.setStatus(OrderStatus.READY);
        o.setDeliveryLat(lat);
        o.setDeliveryLng(lng);
        return o;
    }

    private static RestaurantEntity restaurant(UUID restId, double lat, double lng) {
        RestaurantEntity r = new RestaurantEntity();
        r.setId(restId);
        r.setLat(lat);
        r.setLng(lng);
        return r;
    }

    private static RiderEntity onlineRider(UUID riderId, int activeOrderCount, int capacity) {
        RiderEntity r = new RiderEntity();
        r.setId(riderId);
        r.setOnline(true);
        r.setLastSeenAt(Instant.now());
        r.setActiveOrderCount(activeOrderCount);
        r.setCapacity(capacity);
        return r;
    }
}
