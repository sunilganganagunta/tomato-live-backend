package com.tomatolive.config;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityScheme;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OpenApiConfig {

    private static final String BEARER_AUTH = "bearerAuth";
    private static final String TRACKING_COOKIE_AUTH = "trackingCookieAuth";

    @Bean
    public OpenAPI tomatoLiveOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Tomato Live — Order Dispatch & Live Tracking API")
                        .version("1.0.0")
                        .description("Modular monolith backend for food delivery order state machine, " +
                                "Redis GEO rider tracking, asynchronous concurrent dispatch, SSE live tracking, " +
                                "HMAC-SHA256 payment webhooks, and tool-grounded AI customer support."))
                .components(new Components()
                        .addSecuritySchemes(BEARER_AUTH,
                                new SecurityScheme()
                                        .name(BEARER_AUTH)
                                        .type(SecurityScheme.Type.HTTP)
                                        .scheme("bearer")
                                        .bearerFormat("JWT"))
                        .addSecuritySchemes(TRACKING_COOKIE_AUTH,
                                new SecurityScheme()
                                        .name("TOMATO_TRACKING")
                                        .type(SecurityScheme.Type.APIKEY)
                                        .in(SecurityScheme.In.COOKIE)
                                        .description("Short-lived order-scoped cookie returned by the tracking-session endpoint.")));
    }
}
