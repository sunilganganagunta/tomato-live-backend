package com.tomatolive.common.ratelimit;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TokenBucketStoreTest {

    @Test
    void enforcesTokenBucketLimitAndRefillsOverTime() {
        TokenBucketStore store = new TokenBucketStore(2, 10_000_000_000L);

        assertThat(store.tryConsume("client", 1, 1, 0)).isTrue();
        assertThat(store.tryConsume("client", 1, 1, 500_000_000L)).isFalse();
        assertThat(store.tryConsume("client", 1, 1, 1_000_000_000L)).isTrue();
    }

    @Test
    void rejectsNewBucketsAtCapacityAndRemovesIdleBuckets() {
        TokenBucketStore store = new TokenBucketStore(2, 1_000_000_000L);

        assertThat(store.tryConsume("one", 1, 1, 0)).isTrue();
        assertThat(store.tryConsume("two", 1, 1, 0)).isTrue();
        assertThat(store.tryConsume("three", 1, 1, 10)).isFalse();
        assertThat(store.size()).isEqualTo(2);

        store.removeExpired(1_000_000_001L);
        assertThat(store.size()).isZero();
        assertThat(store.tryConsume("three", 1, 1, 1_000_000_001L)).isTrue();
        assertThat(store.size()).isEqualTo(1);
    }

    @Test
    void performsInitialCleanupWhenMonotonicClockValueIsNegative() {
        TokenBucketStore store = new TokenBucketStore(1, 10);

        assertThat(store.tryConsume("expired", 1, 1, -100)).isTrue();
        assertThat(store.tryConsume("replacement", 1, 1, -90)).isTrue();
        assertThat(store.size()).isEqualTo(1);
    }
}
