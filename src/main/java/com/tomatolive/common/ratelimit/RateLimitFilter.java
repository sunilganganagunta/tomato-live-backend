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
import org.springframework.beans.factory.annotation.Value;

import java.io.IOException;
import java.time.Instant;
import java.util.regex.Pattern;

/**
 * Per-instance token-bucket limits for critical endpoints. The store is bounded
 * to 10,000 idle-expiring client buckets; forwarded addresses require trusted proxies.
 */
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Pattern RIDER_LOCATION_PATH = Pattern.compile("^/api/riders/[^/]+/location$");

    private final TomatoLiveProperties properties;
    private final ObjectMapper objectMapper;
    private final ClientAddressResolver clientAddressResolver;
    private final TokenBucketStore buckets = new TokenBucketStore(10_000, 600_000_000_000L);

    public RateLimitFilter(TomatoLiveProperties properties,
                           ObjectMapper objectMapper,
                           @Value("${tomatolive.rate-limit.trusted-proxies:}") String trustedProxyCidrs) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.clientAddressResolver = new ClientAddressResolver(trustedProxyCidrs);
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
        if (!buckets.tryConsume(bucketKey, rule.capacity, rule.refillPerSecond, System.nanoTime())) {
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
        if (RIDER_LOCATION_PATH.matcher(path).matches()) {
            return new Rule("location_update", 600, 10.0);
        }
        if ("/api/support/ask".equals(path)) {
            return new Rule("ai_support", 30, 0.5);
        }
        if ("/api/payments/webhook".equals(path)) {
            return new Rule("payment_webhook", 600, 10.0);
        }
        if ("/api/eval/actors".equals(path)) {
            return new Rule("eval_actors", 10, 1.0 / 6.0);
        }
        return null;
    }

    private String resolveIdentity(HttpServletRequest request) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getPrincipal() != null
                && !"anonymousUser".equals(auth.getPrincipal())) {
            return auth.getName();
        }
        return clientAddressResolver.resolve(request.getRemoteAddr(), request.getHeader("X-Forwarded-For"));
    }

    private record Rule(String name, double capacity, double refillPerSecond) {}
}
