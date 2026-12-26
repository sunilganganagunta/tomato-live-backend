package com.tomatolive.integration;

import com.tomatolive.auth.domain.RoleEntity;
import com.tomatolive.auth.domain.RoleName;
import com.tomatolive.auth.domain.UserEntity;
import com.tomatolive.auth.repository.RoleRepository;
import com.tomatolive.auth.repository.UserRepository;
import com.tomatolive.auth.security.AuthenticatedUser;
import com.tomatolive.common.exception.ApiException;
import com.tomatolive.customer.domain.CustomerEntity;
import com.tomatolive.customer.repository.CustomerRepository;
import com.tomatolive.dispatch.domain.DispatchJobEntity;
import com.tomatolive.dispatch.domain.DispatchJobStatus;
import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderAssignmentRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.dispatch.service.OfferManagementService;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.domain.PaymentStatus;
import com.tomatolive.order.dto.OrderDtos.UpdateOrderStatusRequest;
import com.tomatolive.order.repository.OrderRepository;
import com.tomatolive.order.service.OrderService;
import com.tomatolive.restaurant.domain.RestaurantEntity;
import com.tomatolive.restaurant.repository.RestaurantRepository;
import com.tomatolive.rider.domain.RiderEntity;
import com.tomatolive.rider.repository.RiderRepository;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("Layer1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("integration-test")
@Import(IntegrationTestIsolationConfiguration.class)
class CancelVsAcceptPostgresIT extends RealInfrastructureIntegrationTestBase {

    @Autowired private OrderService orderService;
    @Autowired private OfferManagementService offerManagementService;
    @Autowired private OrderRepository orderRepository;
    @Autowired private DispatchJobRepository dispatchJobRepository;
    @Autowired private RiderOfferRepository riderOfferRepository;
    @Autowired private RiderAssignmentRepository riderAssignmentRepository;
    @Autowired private RiderRepository riderRepository;
    @Autowired private CustomerRepository customerRepository;
    @Autowired private RestaurantRepository restaurantRepository;
    @Autowired private UserRepository userRepository;
    @Autowired private RoleRepository roleRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    @Test
    void concurrentCancellationAndOfferAcceptanceNeverDeadlocksOrLeaksCapacityOnPostgres() throws Exception {
        UUID customerId = seedCustomer();
        SeededRestaurant rest = seedRestaurant();
        SeededRider rider = seedRider(1);

        int rounds = 12;
        AtomicInteger unexpectedErrors = new AtomicInteger(0);
        AtomicInteger cancelWins = new AtomicInteger(0);
        AtomicInteger acceptFirstWins = new AtomicInteger(0);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int i = 0; i < rounds; i++) {
                UUID orderId = seedReadyOrderWithJob(customerId, rest.actorId());
                UUID offerId = seedPendingOffer(orderId, rider.actorId());

                CountDownLatch ready = new CountDownLatch(2);
                CountDownLatch go = new CountDownLatch(1);

                Future<Boolean> cancelFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    orderService.updateOrderStatus(
                            orderId,
                            new UpdateOrderStatusRequest(OrderStatus.CANCELLED, "Race cancel round " + orderId),
                            rest.principal());
                    return true;
                });

                Future<String> acceptFuture = pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    try {
                        offerManagementService.acceptOffer(rider.actorId(), offerId, rider.principal());
                        return "ACCEPTED";
                    } catch (ApiException ex) {
                        if (ex.getStatus().value() == 409) {
                            return "REJECTED_409:" + ex.getCode();
                        }
                        throw ex;
                    }
                });

                assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
                go.countDown();

                try {
                    boolean cancelled = cancelFuture.get(15, TimeUnit.SECONDS);
                    String acceptOutcome = acceptFuture.get(15, TimeUnit.SECONDS);
                    assertThat(cancelled).isTrue();
                    if ("ACCEPTED".equals(acceptOutcome)) {
                        acceptFirstWins.incrementAndGet();
                    } else {
                        assertThat(acceptOutcome).startsWith("REJECTED_409:");
                        cancelWins.incrementAndGet();
                    }
                } catch (Throwable ex) {
                    unexpectedErrors.incrementAndGet();
                    throw new AssertionError("Concurrent cancel vs accept failed unexpectedly on round " + i, ex);
                }

                OrderEntity finalOrder = orderRepository.findById(orderId).orElseThrow();
                assertThat(finalOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);
                assertThat(riderAssignmentRepository.findByOrderIdAndActiveTrue(orderId)).isEmpty();

                DispatchJobEntity finalJob = dispatchJobRepository.findByOrderId(orderId).orElseThrow();
                assertThat(finalJob.getStatus()).isEqualTo(DispatchJobStatus.CANCELLED);

                RiderOfferEntity finalOffer = riderOfferRepository.findById(offerId).orElseThrow();
                assertThat(finalOffer.getStatus()).isIn(OfferStatus.ACCEPTED, OfferStatus.SUPERSEDED);

                RiderEntity updatedRider = riderRepository.findById(rider.actorId()).orElseThrow();
                assertThat(updatedRider.getActiveOrderCount()).isZero();
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(unexpectedErrors.get()).isZero();
        assertThat(cancelWins.get() + acceptFirstWins.get()).isEqualTo(rounds);
        assertThat(riderAssignmentRepository.countByRiderIdAndActiveTrue(rider.actorId())).isZero();
    }

    private UUID seedCustomer() {
        UUID userId = UUID.randomUUID();
        UserEntity user = createUser(userId, "cancel-cust-" + userId + "@test.local", RoleName.CUSTOMER);
        UUID custId = UUID.randomUUID();
        CustomerEntity customer = new CustomerEntity();
        customer.setId(custId);
        customer.setUserId(user.getId());
        customer.setName("Race Customer");
        customerRepository.saveAndFlush(customer);
        return custId;
    }

    private SeededRestaurant seedRestaurant() {
        UUID userId = UUID.randomUUID();
        createUser(userId, "cancel-rest-" + userId + "@test.local", RoleName.RESTAURANT);
        UUID restId = UUID.randomUUID();
        RestaurantEntity rest = new RestaurantEntity();
        rest.setId(restId);
        rest.setUserId(userId);
        rest.setName("Race Kitchen");
        rest.setAddress("MG Road");
        rest.setLat(12.9716);
        rest.setLng(77.5946);
        rest.setOpen(true);
        restaurantRepository.saveAndFlush(rest);
        return new SeededRestaurant(
                restId,
                new AuthenticatedUser(userId, restId, "cancel-rest@test.local", "", RoleName.RESTAURANT, true));
    }

    private SeededRider seedRider(int capacity) {
        UUID userId = UUID.randomUUID();
        createUser(userId, "cancel-rider-" + userId + "@test.local", RoleName.RIDER);
        UUID riderId = UUID.randomUUID();
        RiderEntity rider = new RiderEntity();
        rider.setId(riderId);
        rider.setUserId(userId);
        rider.setName("Race Rider");
        rider.setCapacity(capacity);
        rider.setActiveOrderCount(0);
        rider.setOnline(true);
        Instant now = Instant.now();
        rider.setLastSeenAt(now);
        rider.setLastLocationTs(now);
        rider.setCurrentLat(12.9720);
        rider.setCurrentLng(77.5950);
        riderRepository.saveAndFlush(rider);
        return new SeededRider(
                riderId,
                new AuthenticatedUser(userId, riderId, "cancel-rider@test.local", "", RoleName.RIDER, true));
    }

    private UserEntity createUser(UUID userId, String email, RoleName roleName) {
        RoleEntity role = roleRepository.findByName(roleName.name()).orElseThrow();
        UserEntity user = new UserEntity();
        user.setId(userId);
        user.setEmail(email);
        user.setPasswordHash(passwordEncoder.encode("Password123!"));
        user.setRole(role);
        user.setRoleName(roleName);
        user.setActive(true);
        return userRepository.saveAndFlush(user);
    }

    private UUID seedReadyOrderWithJob(UUID customerId, UUID restaurantId) {
        Instant now = Instant.now();
        UUID orderId = UUID.randomUUID();
        OrderEntity order = new OrderEntity();
        order.setId(orderId);
        order.setCustomerId(customerId);
        order.setRestaurantId(restaurantId);
        order.setStatus(OrderStatus.READY);
        order.setPaymentStatus(PaymentStatus.PAID);
        order.setSubtotal(BigDecimal.valueOf(250));
        order.setTaxAmount(BigDecimal.ZERO);
        order.setDeliveryFee(BigDecimal.ZERO);
        order.setTotal(BigDecimal.valueOf(250));
        order.setDeliveryLat(12.9750);
        order.setDeliveryLng(77.5990);
        order.setPaidAt(now);
        order.setAcceptedAt(now);
        order.setReadyAt(now);
        orderRepository.saveAndFlush(order);

        DispatchJobEntity job = new DispatchJobEntity();
        job.setId(UUID.randomUUID());
        job.setOrderId(orderId);
        job.setStatus(DispatchJobStatus.OFFER_SENT);
        dispatchJobRepository.saveAndFlush(job);
        return orderId;
    }

    private UUID seedPendingOffer(UUID orderId, UUID riderId) {
        Instant now = Instant.now();
        UUID offerId = UUID.randomUUID();
        RiderOfferEntity offer = new RiderOfferEntity();
        offer.setId(offerId);
        offer.setOrderId(orderId);
        offer.setRiderId(riderId);
        offer.setStatus(OfferStatus.PENDING);
        offer.setOfferedAt(now);
        offer.setExpiresAt(now.plusSeconds(30));
        offer.setDistanceKm(0.2);
        offer.setScore(0.2);
        riderOfferRepository.saveAndFlush(offer);
        return offerId;
    }

    private record SeededRestaurant(UUID actorId, AuthenticatedUser principal) {}
    private record SeededRider(UUID actorId, AuthenticatedUser principal) {}
}
