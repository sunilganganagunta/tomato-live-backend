package com.tomatolive.dispatch.service;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.dispatch.domain.DispatchJobEntity;
import com.tomatolive.dispatch.domain.DispatchJobStatus;
import com.tomatolive.dispatch.repository.DispatchJobRepository;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.*;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Independent background worker consuming Redis Stream dispatch jobs via Consumer Groups,
 * plus an outbox retry & stale PEL recovery loop so zero jobs are lost on worker crash or Redis restart.
 */
@Component
public class DispatchStreamWorker {

    private static final Logger log = LoggerFactory.getLogger(DispatchStreamWorker.class);

    private final StringRedisTemplate redisTemplate;
    private final DispatchEngineService dispatchEngineService;
    private final DispatchJobRepository dispatchJobRepository;
    private final DispatchQueuePublisher queuePublisher;
    private final TomatoLiveProperties properties;

    private final String consumerName = "worker-" + UUID.randomUUID().toString().substring(0, 8);
    private final AtomicBoolean groupInitialized = new AtomicBoolean(false);

    public DispatchStreamWorker(StringRedisTemplate redisTemplate,
                                DispatchEngineService dispatchEngineService,
                                DispatchJobRepository dispatchJobRepository,
                                DispatchQueuePublisher queuePublisher,
                                TomatoLiveProperties properties) {
        this.redisTemplate = redisTemplate;
        this.dispatchEngineService = dispatchEngineService;
        this.dispatchJobRepository = dispatchJobRepository;
        this.queuePublisher = queuePublisher;
        this.properties = properties;
    }

    @PostConstruct
    public void initConsumerGroup() {
        ensureConsumerGroup();
    }

    private void ensureConsumerGroup() {
        if (!properties.getDispatch().isWorkerEnabled() || groupInitialized.get()) {
            return;
        }
        String streamKey = properties.getDispatch().getStreamKey();
        String group = properties.getDispatch().getConsumerGroup();
        try {
            try {
                redisTemplate.opsForStream().createGroup(streamKey, ReadOffset.from("0-0"), group);
                log.info("Created Redis Stream consumer group '{}' on '{}'", group, streamKey);
            } catch (Exception existsOrNoStream) {
                // Create empty stream if it doesn't exist, then create group
                if (!Boolean.TRUE.equals(redisTemplate.hasKey(streamKey))) {
                    RecordId initId = redisTemplate.opsForStream().add(
                            StreamRecords.string(java.util.Map.of("init", "true")).withStreamKey(streamKey));
                    redisTemplate.opsForStream().createGroup(streamKey, ReadOffset.from("0-0"), group);
                    if (initId != null) {
                        redisTemplate.opsForStream().delete(streamKey, initId);
                    }
                }
            }
            groupInitialized.set(true);
        } catch (Exception ex) {
            log.debug("Redis Stream group setup deferred (error type={})", ex.getClass().getSimpleName());
        }
    }

    @Scheduled(fixedDelay = 50)
    public void pollStream() {
        if (!properties.getDispatch().isWorkerEnabled()) {
            return;
        }
        ensureConsumerGroup();
        if (!groupInitialized.get()) {
            return;
        }

        String streamKey = properties.getDispatch().getStreamKey();
        String group = properties.getDispatch().getConsumerGroup();

        try {
            @SuppressWarnings("unchecked")
            List<MapRecord<String, Object, Object>> messages = redisTemplate.opsForStream().read(
                    Consumer.from(group, consumerName),
                    StreamReadOptions.empty().count(50).block(Duration.ofMillis(25)),
                    StreamOffset.create(streamKey, ReadOffset.lastConsumed())
            );
            if (messages == null || messages.isEmpty()) {
                return;
            }
            for (MapRecord<String, Object, Object> msg : messages) {
                handleRecord(streamKey, group, msg);
            }
        } catch (Exception ex) {
            groupInitialized.set(false);
            log.debug("Redis Stream poll failed (error type={})", ex.getClass().getSimpleName());
        }
    }

    /**
     * Recovers pending messages from crashed workers AND retries QUEUED / EXHAUSTED DB outbox jobs.
     */
    @Scheduled(fixedDelay = 1000)
    @Transactional
    public void recoverAndRetryJobs() {
        if (!properties.getDispatch().isWorkerEnabled()) {
            return;
        }

        // 1. Reclaim stale un-ACKed messages from Redis Stream PEL (crashed worker recovery)
        reclaimPendingRedisMessages();

        // 2. Retry DB outbox jobs (handles EXHAUSTED orders waiting for riders, or jobs when Redis was briefly down)
        Instant now = Instant.now();
        List<DispatchJobEntity> dueJobs = dispatchJobRepository.findDueRetryJobsForUpdate(
                List.of(DispatchJobStatus.QUEUED, DispatchJobStatus.EXHAUSTED),
                now,
                PageRequest.of(0, 100)
        );
        for (DispatchJobEntity job : dueJobs) {
            // Skip jobs created < 1 second ago if they are QUEUED (let primary stream consumer handle first)
            if (job.getStatus() == DispatchJobStatus.QUEUED &&
                    job.getUpdatedAt().isAfter(now.minusSeconds(2))) {
                continue;
            }
            if (job.getAttemptCount() >= properties.getDispatch().getMaxRetries() * 12) {
                job.setStatus(DispatchJobStatus.DEAD_LETTER);
                dispatchJobRepository.save(job);
                queuePublisher.publishDeadLetter(job.getOrderId(), "Max retry budget exceeded");
                continue;
            }
            dispatchEngineService.processOrderDispatch(job.getOrderId());
        }
    }

    private void reclaimPendingRedisMessages() {
        if (!groupInitialized.get()) {
            return;
        }
        String streamKey = properties.getDispatch().getStreamKey();
        String group = properties.getDispatch().getConsumerGroup();
        try {
            PendingMessages pending = redisTemplate.opsForStream()
                    .pending(streamKey, group, Range.unbounded(), 20);
            if (pending == null || pending.isEmpty()) {
                return;
            }
            for (PendingMessage pm : pending) {
                if (pm.getElapsedTimeSinceLastDelivery().compareTo(Duration.ofSeconds(15)) >= 0) {
                    List<MapRecord<String, Object, Object>> claimed = redisTemplate.opsForStream().claim(
                            streamKey, group, consumerName, Duration.ofSeconds(15), pm.getId());
                    if (claimed != null) {
                        for (MapRecord<String, Object, Object> msg : claimed) {
                            handleRecord(streamKey, group, msg);
                        }
                    }
                }
            }
        } catch (Exception ex) {
            log.debug("PEL recovery skipped (error type={})", ex.getClass().getSimpleName());
        }
    }

    private void handleRecord(String streamKey, String group, MapRecord<String, Object, Object> msg) {
        Object rawOrderId = msg.getValue().get("orderId");
        if (rawOrderId == null) {
            redisTemplate.opsForStream().acknowledge(streamKey, group, msg.getId());
            return;
        }
        UUID orderId;
        try {
            orderId = UUID.fromString(rawOrderId.toString());
        } catch (IllegalArgumentException e) {
            redisTemplate.opsForStream().acknowledge(streamKey, group, msg.getId());
            return;
        }

        try {
            dispatchEngineService.processOrderDispatch(orderId);
            redisTemplate.opsForStream().acknowledge(streamKey, group, msg.getId());
        } catch (Exception ex) {
            log.warn("Error dispatching order {} (msgId={}, error type={})",
                    orderId, msg.getId(), ex.getClass().getSimpleName());
            // Do not ACK immediately so PEL recovery retries, or handle DLQ after max attempts
        }
    }
}
