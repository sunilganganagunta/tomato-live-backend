package com.tomatolive.config;

import jakarta.annotation.PostConstruct;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Set;

/**
 * Ensures production deployments never boot with local development or test placeholder secrets.
 */
@Component
public class ProductionSecurityValidator {

    private static final String EVAL_WEBHOOK_SECRET = "whsec_aiopen_r2_test";

    private static final Set<String> DISALLOWED_SECRETS = Set.of(
            "tomato-live-local-dev-secret-key-at-least-32-bytes-long-2026",
            "change-this-to-a-secure-256-bit-base64-or-hex-secret-key-in-production",
            "replace-with-secure-64-char-hex-secret",
            "replace-with-secure-webhook-secret"
    );

    private final Environment environment;
    private final TomatoLiveProperties properties;

    public ProductionSecurityValidator(Environment environment, TomatoLiveProperties properties) {
        this.environment = environment;
        this.properties = properties;
    }

    @PostConstruct
    public void validateProductionSecrets() {
        boolean isProd = Arrays.asList(environment.getActiveProfiles()).contains("production");
        if (!isProd) {
            return;
        }
        String jwtSecret = properties.getSecurity().getJwtSecret();
        String webhookSecret = properties.getPayment().getWebhookSecret();

        if (isPlaceholder(jwtSecret) || jwtSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException("Production profile requires a unique JWT_SECRET (>= 32 characters) via environment variable.");
        }
        if (isPlaceholder(webhookSecret) || webhookSecret.length() < 16 || jwtSecret.equals(webhookSecret)) {
            throw new IllegalStateException("Production profile requires a unique PAYMENT_WEBHOOK_SECRET (>= 16 characters) via environment variable.");
        }
        if (EVAL_WEBHOOK_SECRET.equals(webhookSecret) && !properties.getEval().isActorsEnabled()) {
            throw new IllegalStateException("Production profile cannot use the evaluation PAYMENT_WEBHOOK_SECRET when EVAL_ACTORS_ENABLED=false.");
        }
        if (properties.getEval().isActorsEnabled()) {
            String evalSecret = properties.getEval().getActorsSecret();
            if (isPlaceholder(evalSecret) || evalSecret.getBytes(StandardCharsets.UTF_8).length < 32
                    || evalSecret.equals(jwtSecret) || evalSecret.equals(webhookSecret)) {
                throw new IllegalStateException("Production profile requires a unique EVAL_ACTORS_SECRET (>= 32 characters) when actor provisioning is enabled.");
            }
        }
    }

    private boolean isPlaceholder(String secret) {
        if (secret == null || secret.isBlank() || DISALLOWED_SECRETS.contains(secret)) {
            return true;
        }
        String normalized = secret.trim().toLowerCase();
        return normalized.startsWith("change-me")
                || normalized.startsWith("change-this")
                || normalized.startsWith("replace-me")
                || normalized.startsWith("replace-with")
                || normalized.startsWith("your-secret")
                || normalized.contains("example");
    }
}
