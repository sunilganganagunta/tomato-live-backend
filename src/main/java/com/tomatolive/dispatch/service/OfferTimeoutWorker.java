package com.tomatolive.dispatch.service;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.DispatchJobStatus;
import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import com.tomatolive.dispatch.repository.RiderOfferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Expires PENDING rider offers after 30 seconds using row-level locking (FOR UPDATE SKIP LOCKED)
 * and re-enqueues the order for the next eligible rider.
 */
@Component
public class OfferTimeoutWorker {

    private static final Logger log = LoggerFactory.getLogger(OfferTimeoutWorker.class);

    private final RiderOfferRepository riderOfferRepository;
    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchQueuePublisher queuePublisher;
    private final TomatoLiveProperties properties;

    public OfferTimeoutWorker(RiderOfferRepository riderOfferRepository,
                              DispatchJobRepository dispatchJobRepository,
                              DispatchQueuePublisher queuePublisher,
                              TomatoLiveProperties properties) {
        this.riderOfferRepository = riderOfferRepository;
        this.dispatchJobRepository = dispatchJobRepository;
        this.queuePublisher = queuePublisher;
        this.properties = properties;
    }

    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void expireTimedOutOffers() {
        if (!properties.getDispatch().isWorkerEnabled()) {
            return;
        }
        Instant now = Instant.now();
        List<RiderOfferEntity> expiredOffers =
                riderOfferRepository.findExpiredPendingOffersForUpdate(now, PageRequest.of(0, 50));

        if (expiredOffers.isEmpty()) {
            return;
        }

        for (RiderOfferEntity offer : expiredOffers) {
            offer.setStatus(OfferStatus.EXPIRED);
            offer.setRespondedAt(now);
            riderOfferRepository.save(offer);

            UUID orderId = offer.getOrderId();
            dispatchJobRepository.findByOrderIdForUpdate(orderId).ifPresent(job -> {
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
