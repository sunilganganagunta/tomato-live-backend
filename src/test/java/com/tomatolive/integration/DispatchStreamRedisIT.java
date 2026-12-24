package com.tomatolive.integration;

import com.tomatolive.dispatch.service.DispatchQueuePublisher;
import com.tomatolive.config.TomatoLiveProperties;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.PendingMessages;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("Layer1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("integration-test")
@Import(IntegrationTestIsolationConfiguration.class)
class DispatchStreamRedisIT extends RealInfrastructureIntegrationTestBase {

    @Autowired
    private DispatchQueuePublisher queuePublisher;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private TomatoLiveProperties properties;

    @AfterEach
    void removeTestDispatchStream() {
        redisTemplate.delete(properties.getDispatch().getStreamKey());
    }

    @Test
    void publishedDispatchMessageEntersPendingListAndAcknowledgementClearsIt() {
        String streamKey = properties.getDispatch().getStreamKey();
        String group = properties.getDispatch().getConsumerGroup();
        UUID orderId = UUID.randomUUID();
        String consumerName = "integration-test-consumer";

        String messageId = queuePublisher.publishOrderReady(orderId);
        assertThat(messageId).isNotBlank();

        redisTemplate.opsForStream().createGroup(streamKey, ReadOffset.from("0-0"), group);

        List<MapRecord<String, Object, Object>> records = redisTemplate.opsForStream().read(
                Consumer.from(group, consumerName),
                StreamReadOptions.empty().count(10),
                StreamOffset.create(streamKey, ReadOffset.lastConsumed()));

        assertThat(records).hasSize(1);
        MapRecord<String, Object, Object> record = records.get(0);
        assertThat(record.getId().getValue()).isEqualTo(messageId);
        assertThat(record.getValue()).containsEntry("orderId", orderId.toString());

        PendingMessages pendingBeforeAck = redisTemplate.opsForStream()
                .pending(streamKey, group, Range.unbounded(), 10);
        assertThat(pendingBeforeAck.isEmpty()).isFalse();

        assertThat(redisTemplate.opsForStream().acknowledge(streamKey, group, record.getId()))
                .isEqualTo(1L);
        PendingMessages pendingAfterAck = redisTemplate.opsForStream()
                .pending(streamKey, group, Range.unbounded(), 10);
        assertThat(pendingAfterAck.isEmpty()).isTrue();
    }
}
