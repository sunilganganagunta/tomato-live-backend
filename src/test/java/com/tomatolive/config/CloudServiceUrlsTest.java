package com.tomatolive.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.env.EnvironmentPostProcessor;
import org.springframework.core.io.support.SpringFactoriesLoader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CloudServiceUrlsTest {

    @Test
    void leavesJdbcUrlsUntouched() {
        assertNull(CloudServiceUrls.toJdbc("jdbc:postgresql://localhost:5432/tomatolive"));
        assertNull(CloudServiceUrls.toJdbc("  "));
        assertNull(CloudServiceUrls.toRedis(null));
    }

    @Test
    void convertsRenderPostgresUrl() {
        CloudServiceUrls.JdbcTarget target = CloudServiceUrls.toJdbc(
                "postgresql://tomato_user:p%40ss@dpg-abc.singapore-postgres.render.com:5432/tomatolive?sslmode=require");

        assertEquals(
                "jdbc:postgresql://dpg-abc.singapore-postgres.render.com:5432/tomatolive?sslmode=require",
                target.jdbcUrl());
        assertEquals("tomato_user", target.username());
        assertEquals("p@ss", target.password());
    }

    @Test
    void convertsInternalRedisUrlWithoutPassword() {
        CloudServiceUrls.RedisTarget target = CloudServiceUrls.toRedis("redis://red-abc:6379");

        assertEquals("red-abc", target.host());
        assertEquals(6379, target.port());
        assertNull(target.password());
        assertFalse(target.ssl());
    }

    @Test
    void convertsTlsRedisUrl() {
        CloudServiceUrls.RedisTarget target = CloudServiceUrls.toRedis("rediss://default:secret@cache.example:6380");

        assertEquals("cache.example", target.host());
        assertEquals(6380, target.port());
        assertEquals("secret", target.password());
        assertTrue(target.ssl());
    }

    @Test
    void rejectsDatabaseUrlMissingDatabaseName() {
        assertThrows(IllegalArgumentException.class,
                () -> CloudServiceUrls.toJdbc("postgresql://user:secret@localhost:5432"));
    }

    @Test
    void registersEnvironmentPostProcessorInSpringFactories() {
        var names = SpringFactoriesLoader.loadFactoryNames(
                EnvironmentPostProcessor.class,
                CloudServiceUrlsTest.class.getClassLoader());
        assertTrue(names.contains(CloudServiceUrlEnvironmentPostProcessor.class.getName()));
    }
}
