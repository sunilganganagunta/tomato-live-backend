package com.tomatolive.config;

import jakarta.annotation.PostConstruct;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;

/**
 * Ensures production deployments never boot with local development or test placeholder secrets.
 */
@Component
public class ProductionSecurityValidator {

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

        if (jwtSecret == null || jwtSecret.isBlank() || jwtSecret.length() < 32 || DISALLOWED_SECRETS.contains(jwtSecret)) {
            throw new IllegalStateException("Production profile requires a unique JWT_SECRET (>= 32 characters) via environment variable.");
        }
        if (webhookSecret == null || webhookSecret.isBlank() || webhookSecret.length() < 16 || DISALLOWED_SECRETS.contains(webhookSecret)) {
            throw new IllegalStateException("Production profile requires a unique PAYMENT_WEBHOOK_SECRET (>= 16 characters) via environment variable.");
        }
        if ("whsec_aiopen_r2_test".equals(webhookSecret) && !properties.getEval().isActorsEnabled()) {
            throw new IllegalStateException("Production profile cannot use the test PAYMENT_WEBHOOK_SECRET unless EVAL_ACTORS_ENABLED=true.");
        }
    }
}
