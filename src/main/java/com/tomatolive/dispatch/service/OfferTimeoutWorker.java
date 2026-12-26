package com.tomatolive.dispatch.service;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.DispatchJobStatus;
import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository.OfferLockKey;
import com.tomatolive.order.domain.OrderEntity;
import com.tomatolive.order.domain.OrderStatus;
import com.tomatolive.order.repository.OrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Expires PENDING rider offers after 30 seconds in canonical lock order
 * (orders -> dispatch_jobs -> rider_offers) and re-enqueues the order for the next eligible rider.
 */
@Component
public class OfferTimeoutWorker {

    private static final Logger log = LoggerFactory.getLogger(OfferTimeoutWorker.class);

    private final RiderOfferRepository riderOfferRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final OrderRepository orderRepository;
    private final DispatchQueuePublisher queuePublisher;
    private final TomatoLiveProperties properties;
    private final TransactionTemplate perOfferTxTemplate;

    public OfferTimeoutWorker(RiderOfferRepository riderOfferRepository,
                              DispatchJobRepository dispatchJobRepository,
                              OrderRepository orderRepository,
                              DispatchQueuePublisher queuePublisher,
                              TomatoLiveProperties properties,
                              PlatformTransactionManager transactionManager) {
        this.riderOfferRepository = riderOfferRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.orderRepository = orderRepository;
        this.queuePublisher = queuePublisher;
        this.properties = properties;
        this.perOfferTxTemplate = new TransactionTemplate(transactionManager);
        this.perOfferTxTemplate.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Scheduled(fixedDelay = 1000)
    public void expireTimedOutOffers() {
        if (!properties.getDispatch().isWorkerEnabled()) {
            return;
        }
        List<OfferLockKey> expiredKeys =
                riderOfferRepository.findExpiredPendingOfferKeys(Instant.now(), PageRequest.of(0, 50));

        if (expiredKeys.isEmpty()) {
            return;
        }

        for (OfferLockKey key : expiredKeys) {
            perOfferTxTemplate.executeWithoutResult(status -> expireOfferInCanonicalOrder(key.getId(), key.getOrderId()));
        }
    }

    private void expireOfferInCanonicalOrder(UUID offerId, UUID orderId) {
        Instant now = Instant.now();
        OrderEntity order = orderRepository.findByIdForUpdate(orderId).orElse(null);
        var jobOpt = dispatchJobRepository.findByOrderIdForUpdate(orderId);
        RiderOfferEntity offer = riderOfferRepository.findByIdForUpdate(offerId).orElse(null);

        if (offer == null || offer.getStatus() != OfferStatus.PENDING || offer.getExpiresAt().isAfter(now)) {
            return;
        }

        offer.setStatus(OfferStatus.EXPIRED);
        offer.setRespondedAt(now);
        riderOfferRepository.save(offer);

        if (order != null && order.getStatus() == OrderStatus.READY) {
            jobOpt.ifPresent(job -> {
                if (job.getStatus() == DispatchJobStatus.OFFER_SENT) {
                    job.setStatus(DispatchJobStatus.QUEUED);
                    job.setNextRetryAt(now);
                    dispatchJobRepository.save(job);
                }
            });
            log.debug("Expired offer {} for order {} (rider {}); re-dispatching.",
                    offer.getId(), orderId, offer.getRiderId());
            queuePublisher.publishOrderReady(orderId);
        }
    }
}
