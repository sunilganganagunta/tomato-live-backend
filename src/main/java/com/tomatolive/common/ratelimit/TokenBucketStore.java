package com.tomatolive.common.ratelimit;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

final class TokenBucketStore {

    private final int maximumBuckets;
    private final long idleTimeoutNanos;
    private final LinkedHashMap<String, TokenBucket> buckets = new LinkedHashMap<>(16, 0.75f, true);
    private long requestsSinceCleanup;
    private long lastCleanupNanos;
    private boolean hasPerformedCleanup;

    TokenBucketStore(int maximumBuckets, long idleTimeoutNanos) {
        if (maximumBuckets < 1 || idleTimeoutNanos < 1) {
            throw new IllegalArgumentException("Bucket capacity and idle timeout must be positive.");
        }
        this.maximumBuckets = maximumBuckets;
        this.idleTimeoutNanos = idleTimeoutNanos;
    }

    synchronized boolean tryConsume(String key, double capacity, double refillPerSecond, long nowNanos) {
        TokenBucket bucket = buckets.get(key);
        if (bucket == null) {
            long cleanupIntervalNanos = Math.max(1, Math.min(60_000_000_000L, idleTimeoutNanos / 4));
            boolean cleanupDue = !hasPerformedCleanup || nowNanos - lastCleanupNanos >= cleanupIntervalNanos;
            if (((++requestsSinceCleanup & 255) == 0 || buckets.size() >= maximumBuckets) && cleanupDue) {
                removeExpired(nowNanos);
                lastCleanupNanos = nowNanos;
                hasPerformedCleanup = true;
            }
            if (buckets.size() >= maximumBuckets) {
                return false;
            }
            bucket = new TokenBucket(capacity, refillPerSecond, nowNanos);
            buckets.put(key, bucket);
        }
        return bucket.tryConsume(nowNanos);
    }

    synchronized void removeExpired(long nowNanos) {
        Iterator<Map.Entry<String, TokenBucket>> iterator = buckets.entrySet().iterator();
        while (iterator.hasNext()) {
            if (nowNanos - iterator.next().getValue().lastAccessNanos >= idleTimeoutNanos) {
                iterator.remove();
            }
        }
    }

    synchronized int size() {
        return buckets.size();
    }

    private static final class TokenBucket {
        private final double capacity;
        private final double refillPerSecond;
        private double tokens;
        private long lastRefillNanos;
        private long lastAccessNanos;

        private TokenBucket(double capacity, double refillPerSecond, long nowNanos) {
            this.capacity = capacity;
            this.refillPerSecond = refillPerSecond;
            this.tokens = capacity;
            this.lastRefillNanos = nowNanos;
            this.lastAccessNanos = nowNanos;
        }

        private boolean tryConsume(long nowNanos) {
            double elapsedSeconds = Math.max(0, nowNanos - lastRefillNanos) / 1_000_000_000.0;
            tokens = Math.min(capacity, tokens + elapsedSeconds * refillPerSecond);
            lastRefillNanos = Math.max(lastRefillNanos, nowNanos);
            lastAccessNanos = Math.max(lastAccessNanos, nowNanos);
            if (tokens < 1.0) {
                return false;
            }
            tokens -= 1.0;
            return true;
        }
    }
}
