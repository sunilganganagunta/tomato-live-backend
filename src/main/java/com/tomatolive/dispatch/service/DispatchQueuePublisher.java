package com.tomatolive.dispatch.service;

import com.tomatolive.config.TomatoLiveProperties;
import com.tomatolive.order.dto.OrderDtos.OrderReadyEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.RedisStreamCommands.XAddOptions;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * Publishes dispatch jobs asynchronously to Redis Streams AFTER DB transaction commit.
 * Ensures the HTTP request marking an order READY returns immediately without blocking on rider selection.
 */
@Service
public class DispatchQueuePublisher {

    private static final Logger log = LoggerFactory.getLogger(DispatchQueuePublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final TomatoLiveProperties properties;

    public DispatchQueuePublisher(StringRedisTemplate redisTemplate, TomatoLiveProperties properties) {
        this.redisTemplate = redisTemplate;
        this.properties = properties;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderReady(OrderReadyEvent event) {
        publishOrderReady(event.orderId());
    }

    private static final long MAX_STREAM_LEN = 10_000L;

    public String publishOrderReady(UUID orderId) {
        String streamKey = properties.getDispatch().getStreamKey();
        try {
            RecordId recordId = redisTemplate.opsForStream().add(
                    StreamRecords.string(Map.of(
                            "orderId", orderId.toString(),
                            "enqueuedAt", Instant.now().toString()
                    )).withStreamKey(streamKey),
                    XAddOptions.maxlen(MAX_STREAM_LEN).approximateTrimming(true)
            );
            String msgId = recordId != null ? recordId.getValue() : null;
            log.debug("Published order {} to Redis Stream {} (msgId={})", orderId, streamKey, msgId);
            return msgId;
        } catch (Exception ex) {
            // DispatchJobEntity is already persisted as QUEUED in PostgreSQL; outbox recovery worker will pick it up.
            log.warn("Failed to push order {} to Redis Stream (DB outbox fallback active, error type={})",
                    orderId, ex.getClass().getSimpleName());
            return null;
        }
    }

    public void publishDeadLetter(UUID orderId, String reason) {
        try {
            redisTemplate.opsForStream().add(
                    StreamRecords.string(Map.of(
                            "orderId", orderId.toString(),
                            "reason", reason != null ? reason : "unknown",
                            "failedAt", Instant.now().toString()
                    )).withStreamKey(properties.getDispatch().getDlqStreamKey()),
                    XAddOptions.maxlen(MAX_STREAM_LEN).approximateTrimming(true)
            );
        } catch (Exception ex) {
            log.error("Failed to publish order {} to DLQ stream (error type={})",
                    orderId, ex.getClass().getSimpleName());
        }
    }
}
