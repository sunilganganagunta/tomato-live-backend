package com.tomatolive.config;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Runs before Spring builds the datasource and the Redis client.
 * When a host gives {@code DATABASE_URL} or {@code REDIS_URL} in its own format,
 * this copies the translated values into the properties the rest of the app already uses.
 */
public class CloudServiceUrlEnvironmentPostProcessor implements EnvironmentPostProcessor {

    @Override
    public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
        Map<String, Object> translated = new LinkedHashMap<>();

        CloudServiceUrls.JdbcTarget jdbc = CloudServiceUrls.toJdbc(environment.getProperty("DATABASE_URL"));
        if (jdbc != null) {
            translated.put("DATABASE_URL", jdbc.jdbcUrl());
            translated.put("spring.datasource.url", jdbc.jdbcUrl());
            if (jdbc.username() != null) {
                translated.put("DATABASE_USERNAME", jdbc.username());
                translated.put("spring.datasource.username", jdbc.username());
            }
            if (jdbc.password() != null) {
                translated.put("DATABASE_PASSWORD", jdbc.password());
                translated.put("spring.datasource.password", jdbc.password());
            }
        }

        CloudServiceUrls.RedisTarget redis = CloudServiceUrls.toRedis(environment.getProperty("REDIS_URL"));
        if (redis != null) {
            translated.put("REDIS_HOST", redis.host());
            translated.put("REDIS_PORT", String.valueOf(redis.port()));
            translated.put("REDIS_SSL", Boolean.toString(redis.ssl()));
            translated.put("spring.data.redis.host", redis.host());
            translated.put("spring.data.redis.port", redis.port());
            translated.put("spring.data.redis.ssl.enabled", redis.ssl());
            if (redis.password() != null) {
                translated.put("REDIS_PASSWORD", redis.password());
                translated.put("spring.data.redis.password", redis.password());
            }
        }

        if (!translated.isEmpty()) {
            environment.getPropertySources().addFirst(new MapPropertySource("cloudServiceUrls", translated));
        }
    }
}
