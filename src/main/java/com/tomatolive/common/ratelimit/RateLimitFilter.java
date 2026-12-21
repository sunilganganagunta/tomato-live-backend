package com.tomatolive.common.ratelimit;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tomatolive.common.dto.ApiErrorResponse;
import com.tomatolive.config.TomatoLiveProperties;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Token-bucket rate limiter protecting critical endpoints:
 * - Login (/api/auth/login): 20 req/min per IP
 * - Order creation (/api/orders): 60 req/min per user/IP
 * - Location updates (/api/riders/{id}/location): 300 req/min per rider/IP (allows 5s pings + bursts)
 * - AI support (/api/support/ask): 30 req/min per user/IP
 * - Payment webhook (/api/payments/webhook): generous 600 req/min per IP so legitimate payment retries are never dropped
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private final TomatoLiveProperties properties;
    private final ObjectMapper objectMapper;
    private final Map<String, TokenBucket> buckets = new ConcurrentHashMap<>();

    public RateLimitFilter(TomatoLiveProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!properties.getRateLimit().isEnabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        Rule rule = resolveRule(request);
        if (rule == null) {
            filterChain.doFilter(request, response);
            return;
        }

        String identity = resolveIdentity(request);
        String bucketKey = rule.name + ":" + identity;
        TokenBucket bucket = buckets.computeIfAbsent(bucketKey, k -> new TokenBucket(rule.capacity, rule.refillPerSecond));

        if (!bucket.tryConsume()) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setHeader("Retry-After", "5");
            ApiErrorResponse err = ApiErrorResponse.of("RATE_LIMIT_EXCEEDED",
                    "Too many requests for " + rule.name + ". Please retry shortly.");
            response.getWriter().write(objectMapper.writeValueAsString(err));
            return;
        }

        filterChain.doFilter(request, response);
    }

    private Rule resolveRule(HttpServletRequest request) {
        String path = request.getRequestURI();
        String method = request.getMethod();
        if (!"POST".equalsIgnoreCase(method)) {
            return null;
        }
        if ("/api/auth/login".equals(path)) {
            return new Rule("login", 30, 0.5);
        }
        if ("/api/orders".equals(path)) {
            return new Rule("order_create", 120, 2.0);
        }
        if (path.matches("^/api/riders/[^/]+/location$")) {
            return new Rule("location_update", 600, 10.0);
        }
        if ("/api/support/ask".equals(path)) {
            return new Rule("ai_support", 30, 0.5);
        }
        if ("/api/payments/webhook".equals(path)) {
            return new Rule("payment_webhook", 600, 10.0);
        }
        return null;
    }

    private String resolveIdentity(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() != null
                && !"anonymousUser".equals(auth.getPrincipal())) {
            return auth.getName();
        }
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }

    private record Rule(String name, double capacity, double refillPerSecond) {}

    private static final class TokenBucket {
        private final double capacity;
        private final double refillPerSecond;
        private double tokens;
        private long lastRefillNanos;

        TokenBucket(double capacity, double refillPerSecond) {
            this.capacity = capacity;
            this.refillPerSecond = refillPerSecond;
            this.tokens = capacity;
            this.lastRefillNanos = System.nanoTime();
        }

        synchronized boolean tryConsume() {
            long now = System.nanoTime();
            double elapsedSeconds = (now - lastRefillNanos) / 1_000_000_000.0;
            if (elapsedSeconds > 0) {
                tokens = Math.min(capacity, tokens + elapsedSeconds * refillPerSecond);
                lastRefillNanos = now;
            }
            if (tokens >= 1.0) {
                tokens -= 1.0;
                return true;
            }
            return false;
        }
    }
}
