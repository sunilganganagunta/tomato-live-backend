package com.tomatolive;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.common.util.HashUtils;
import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.*;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.dispatch.service.DispatchEngineService;
import com.tomatolive.dispatch.service.OfferManagementService;
import com.tomatolive.dispatch.service.OfferTimeoutWorker;
import com.tomatolive.eval.EvalActorsDtos;
import com.tomatolive.eval.EvalActorsService;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.domain.PaymentStatus;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.repository.RiderRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * G1: Comprehensive Dispatch Race Integration Tests + 100-rider / 300-order concurrency stress test.
 */
class DispatchRaceIntegrationTest extends BaseIntegrationTest {

    @Autowired
    private EvalActorsService evalActorsService;

    @Autowired
    private DispatchEngineService dispatchEngineService;

    @Autowired
    private OfferManagementService offerManagementService;

    @Autowired
    private OfferTimeoutWorker offerTimeoutWorker;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private RiderRepository riderRepository;

    @Autowired
    private RiderOfferRepository riderOfferRepository;

    @Autowired
    private RiderAssignmentRepository riderAssignmentRepository;

    @Autowired
    private DispatchJobRepository dispatchJobRepository;

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private TomatoLiveProperties properties;

    @Test
    void twoRidersAttemptingToAcceptSameOrderProducesZeroDoubleAssignment() throws Exception {
        var actors = evalActorsService.generateActors(
                new EvalActorsDtos.EvalActorsRequest(2, 1, 1, new EvalActorsDtos.NearPoint(12.9716, 77.5946), 2));
        UUID restId = actors.restaurants().get(0).id();
        UUID custId = actors.customers().get(0).id();
        UUID rider1 = actors.riders().get(0).id();
        UUID rider2 = actors.riders().get(1).id();

        OrderEntity order = createReadyOrder(custId, restId);

        RiderOfferEntity offer1 = createOffer(order.getId(), rider1, Instant.now().plusSeconds(30));
        RiderOfferEntity offer2 = createOffer(order.getId(), rider2, Instant.now().plusSeconds(30));

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Future<Boolean> f1 = pool.submit(() -> tryAccept(rider1, offer1.getId(), ready, go));
        Future<Boolean> f2 = pool.submit(() -> tryAccept(rider2, offer2.getId(), ready, go));

        ready.await();
        go.countDown();

        boolean r1Success = f1.get(10, TimeUnit.SECONDS);
        boolean r2Success = f2.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(r1Success ^ r2Success).isTrue();
        assertThat(riderAssignmentRepository.findByOrderIdAndActiveTrue(order.getId())).isPresent();
        long activeCount = riderAssignmentRepository.findAll().stream()
                .filter(a -> a.getOrderId().equals(order.getId()) && a.isActive()).count();
        assertThat(activeCount).isEqualTo(1);
    }

    @Test
    void oneRiderAcceptingSimultaneouslyBeyondCapacityNeverExceedsLimit() throws Exception {
        var actors = evalActorsService.generateActors(
                new EvalActorsDtos.EvalActorsRequest(1, 1, 3, new EvalActorsDtos.NearPoint(12.9716, 77.5946), 2));
        UUID restId = actors.restaurants().get(0).id();
        UUID riderId = actors.riders().get(0).id();

        List<RiderOfferEntity> offers = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            OrderEntity order = createReadyOrder(actors.customers().get(i).id(), restId);
            offers.add(createOffer(order.getId(), riderId, Instant.now().plusSeconds(30)));
        }

        ExecutorService pool = Executors.newFixedThreadPool(3);
        CountDownLatch ready = new CountDownLatch(3);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Boolean>> results = new ArrayList<>();
        for (RiderOfferEntity offer : offers) {
            results.add(pool.submit(() -> tryAccept(riderId, offer.getId(), ready, go)));
        }
        ready.await();
        go.countDown();

        int successes = 0;
        for (Future<Boolean> f : results) {
            if (f.get(10, TimeUnit.SECONDS)) {
                successes++;
            }
        }
        pool.shutdown();

        assertThat(successes).isEqualTo(2);
        RiderEntity rider = riderRepository.findById(riderId).orElseThrow();
        assertThat(rider.getActiveOrderCount()).isEqualTo(2);
        assertThat(riderAssignmentRepository.countByRiderIdAndActiveTrue(riderId)).isEqualTo(2);
    }

    @Test
    void acceptanceRacingWithOfferExpirationCannotAssignExpiredOffer() throws Exception {
        var actors = evalActorsService.generateActors(
                new EvalActorsDtos.EvalActorsRequest(2, 1, 1, new EvalActorsDtos.NearPoint(12.9716, 77.5946), 2));
        UUID restId = actors.restaurants().get(0).id();
        UUID custId = actors.customers().get(0).id();
        UUID rider1 = actors.riders().get(0).id();

        OrderEntity order = createReadyOrder(custId, restId);
        RiderOfferEntity expiredOffer = createOffer(order.getId(), rider1, Instant.now().minusSeconds(1));

        // Run expiration worker and late acceptance concurrently
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);

        Future<?> timeoutFuture = pool.submit(() -> {
            ready.countDown();
            go.await();
            properties.getDispatch().setWorkerEnabled(true);
            offerTimeoutWorker.expireTimedOutOffers();
            properties.getDispatch().setWorkerEnabled(false);
            return null;
        });
        Future<Boolean> acceptFuture = pool.submit(() -> tryAccept(rider1, expiredOffer.getId(), ready, go));

        ready.await();
        go.countDown();
        timeoutFuture.get(10, TimeUnit.SECONDS);
        boolean accepted = acceptFuture.get(10, TimeUnit.SECONDS);
        pool.shutdown();

        assertThat(accepted).isFalse();
        RiderOfferEntity updated = riderOfferRepository.findById(expiredOffer.getId()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(OfferStatus.EXPIRED);
        assertThat(riderAssignmentRepository.findByOrderIdAndActiveTrue(order.getId())).isEmpty();
    }

    @Test
    void duplicateDispatchEventsAndSimultaneousReadyEventsCreateOnlyOnePendingOffer() throws Exception {
        var actors = evalActorsService.generateActors(
                new EvalActorsDtos.EvalActorsRequest(3, 1, 1, new EvalActorsDtos.NearPoint(12.9716, 77.5946), 2));
        UUID restId = actors.restaurants().get(0).id();
        UUID custId = actors.customers().get(0).id();

        OrderEntity order = createReadyOrder(custId, restId);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        CountDownLatch ready = new CountDownLatch(4);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                dispatchEngineService.processOrderDispatch(order.getId());
                return null;
            }));
        }
        ready.await();
        go.countDown();
        for (Future<?> f : futures) {
            f.get(10, TimeUnit.SECONDS);
        }
        pool.shutdown();

        long pendingCount = riderOfferRepository.findByOrderId(order.getId()).stream()
                .filter(o -> o.getStatus() == OfferStatus.PENDING).count();
        assertThat(pendingCount).isEqualTo(1);
    }

    @Test
    void offlineRiderCannotAcceptOfferAndIsExcludedFromDispatch() {
        var actors = evalActorsService.generateActors(
                new EvalActorsDtos.EvalActorsRequest(1, 1, 1, new EvalActorsDtos.NearPoint(12.9716, 77.5946), 2));
        UUID restId = actors.restaurants().get(0).id();
        UUID custId = actors.customers().get(0).id();
        UUID riderId = actors.riders().get(0).id();

        OrderEntity order = createReadyOrder(custId, restId);
        RiderOfferEntity offer = createOffer(order.getId(), riderId, Instant.now().plusSeconds(30));

        // Rider goes offline (lastSeenAt > 60s ago)
        RiderEntity rider = riderRepository.findById(riderId).orElseThrow();
        rider.setOnline(false);
        rider.setLastSeenAt(Instant.now().minusSeconds(120));
        riderRepository.save(rider);

        AuthenticatedUser riderPrincipal = new AuthenticatedUser(UUID.randomUUID(), riderId, "r@test.com", "", RoleName.RIDER, true);
        assertThatThrownBy(() -> offerManagementService.acceptOffer(riderId, offer.getId(), riderPrincipal))
                .isInstanceOf(ApiException.class)
                .hasMessageContaining("offline");
    }

    @Test
    void hundredRidersAndThreeHundredOrdersConcurrentDispatchHasZeroDoubleAssignmentsOrCapacityViolations() throws Exception {
        var actors = evalActorsService.generateActors(
                new EvalActorsDtos.EvalActorsRequest(100, 10, 100, new EvalActorsDtos.NearPoint(12.9716, 77.5946), 2));

        List<UUID> orderIds = new ArrayList<>(300);
        for (int i = 0; i < 300; i++) {
            UUID custId = actors.customers().get(i % 100).id();
            UUID restId = actors.restaurants().get(i % 10).id();
            orderIds.add(createReadyOrder(custId, restId).getId());
        }

        // Dispatch all 300 orders concurrently across 16 worker threads + riders accepting concurrently
        ExecutorService dispatchPool = Executors.newFixedThreadPool(16);
        List<Future<?>> dispatchFutures = new ArrayList<>();
        for (UUID oid : orderIds) {
            dispatchFutures.add(dispatchPool.submit(() -> dispatchEngineService.processOrderDispatch(oid)));
        }
        for (Future<?> f : dispatchFutures) {
            f.get(30, TimeUnit.SECONDS);
        }
        dispatchPool.shutdown();

        // Concurrently accept all pending offers from all 100 riders (multiple threads trying to race)
        ExecutorService acceptPool = Executors.newFixedThreadPool(20);
        AtomicInteger acceptedCount = new AtomicInteger();
        List<RiderOfferEntity> pendingOffers = riderOfferRepository.findAll().stream()
                .filter(o -> o.getStatus() == OfferStatus.PENDING)
                .toList();

        List<Future<?>> acceptFutures = new ArrayList<>();
        for (RiderOfferEntity offer : pendingOffers) {
            acceptFutures.add(acceptPool.submit(() -> {
                AuthenticatedUser caller = new AuthenticatedUser(
                        UUID.randomUUID(), offer.getRiderId(), "r@eval", "", RoleName.RIDER, true);
                try {
                    offerManagementService.acceptOffer(offer.getRiderId(), offer.getId(), caller);
                    acceptedCount.incrementAndGet();
                } catch (ApiException ignored) {
                }
            }));
        }
        for (Future<?> f : acceptFutures) {
            f.get(30, TimeUnit.SECONDS);
        }
        acceptPool.shutdown();

        // Verify ZERO double assignments across all 300 orders
        Map<UUID, Long> activePerOrder = new HashMap<>();
        for (RiderAssignmentEntity a : riderAssignmentRepository.findAll()) {
            if (a.isActive()) {
                activePerOrder.merge(a.getOrderId(), 1L, Long::sum);
            }
        }
        long duplicateAssignments = activePerOrder.values().stream().filter(c -> c > 1).count();
        assertThat(duplicateAssignments).isZero();

        // Verify ZERO capacity violations across all 100 riders
        long capacityViolations = actors.riders().stream()
                .map(r -> riderRepository.findById(r.id()).orElseThrow())
                .filter(r -> r.getActiveOrderCount() > r.getCapacity() || r.getActiveOrderCount() < 0)
                .count();
        assertThat(capacityViolations).isZero();
        assertThat(acceptedCount.get()).isGreaterThan(0);
    }

    private OrderEntity createReadyOrder(UUID customerId, UUID restaurantId) {
        OrderEntity order = new OrderEntity();
        order.setId(UUID.randomUUID());
        order.setCustomerId(customerId);
        order.setRestaurantId(restaurantId);
        order.setStatus(OrderStatus.READY);
        order.setPaymentStatus(PaymentStatus.PAID);
        order.setTotal(BigDecimal.valueOf(250));
        order.setDeliveryLat(12.9760);
        order.setDeliveryLng(77.5980);
        order.setPaidAt(Instant.now());
        order.setAcceptedAt(Instant.now());
        order.setReadyAt(Instant.now());
        orderRepository.save(order);

        DispatchJobEntity job = new DispatchJobEntity();
        job.setId(UUID.randomUUID());
        job.setOrderId(order.getId());
        job.setStatus(DispatchJobStatus.QUEUED);
        dispatchJobRepository.save(job);
        return order;
    }

    private RiderOfferEntity createOffer(UUID orderId, UUID riderId, Instant expiresAt) {
        RiderOfferEntity offer = new RiderOfferEntity();
        offer.setId(UUID.randomUUID());
        offer.setOrderId(orderId);
        offer.setRiderId(riderId);
        offer.setStatus(OfferStatus.PENDING);
        offer.setOfferedAt(Instant.now());
        offer.setExpiresAt(expiresAt);
        offer.setDistanceKm(1.0);
        return riderOfferRepository.save(offer);
    }

    private boolean tryAccept(UUID riderId, UUID offerId, CountDownLatch ready, CountDownLatch go) throws InterruptedException {
        ready.countDown();
        go.await();
        AuthenticatedUser caller = new AuthenticatedUser(UUID.randomUUID(), riderId, "r@test.com", "", RoleName.RIDER, true);
        try {
            offerManagementService.acceptOffer(riderId, offerId, caller);
            return true;
        } catch (Exception ex) {
            return false;
        }
    }
}
