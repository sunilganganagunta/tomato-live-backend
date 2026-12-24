package com.tomatolive.integration;

import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.Ports;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.utility.DockerImageName;

import java.util.UUID;

abstract class RealInfrastructureIntegrationTestBase {

    static final String POSTGIS_IMAGE = "postgis/postgis:16-3.4-alpine";
    static final String REDIS_IMAGE = "redis:7.4-alpine";
    static final int POSTGRES_PORT = 5432;
    static final int REDIS_PORT = 6379;
    static final int REDIS_DATABASE = 15;

    private static final String LOOPBACK = "127.0.0.1";
    private static final String RUN_ID = UUID.randomUUID().toString().replace("-", "");
    private static final String DATABASE_NAME = "tomatolive_it_" + RUN_ID;
    private static final String REDIS_NAMESPACE = "tomatolive:it:" + RUN_ID;

    private static final PostgreSQLContainer<?> POSTGRES = createPostgresContainer();
    private static final GenericContainer<?> REDIS = createRedisContainer();

    static {
        POSTGRES.start();
        try {
            REDIS.start();
        } catch (RuntimeException ex) {
            POSTGRES.stop();
            throw ex;
        }
    }

    @DynamicPropertySource
    static void registerContainerProperties(DynamicPropertyRegistry registry) {
        registry.add("DATABASE_URL", RealInfrastructureIntegrationTestBase::postgresJdbcUrl);
        registry.add("DATABASE_USERNAME", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getUsername();
        });
        registry.add("DATABASE_PASSWORD", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getPassword();
        });
        registry.add("spring.datasource.url", RealInfrastructureIntegrationTestBase::postgresJdbcUrl);
        registry.add("spring.datasource.username", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getUsername();
        });
        registry.add("spring.datasource.password", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getPassword();
        });
        registry.add("spring.datasource.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.type", () -> "com.zaxxer.hikari.HikariDataSource");
        registry.add("spring.datasource.jndi-name", () -> "false");
        registry.add("spring.datasource.hikari.jdbc-url", RealInfrastructureIntegrationTestBase::postgresJdbcUrl);
        registry.add("spring.datasource.hikari.username", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getUsername();
        });
        registry.add("spring.datasource.hikari.password", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getPassword();
        });
        registry.add("spring.datasource.hikari.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.datasource.hikari.data-source-class-name", () -> "");
        registry.add("spring.datasource.hikari.data-source-jndi-name", () -> "");
        registry.add("spring.datasource.hikari.data-source-properties.serverName",
                () -> postgresHost());
        registry.add("spring.datasource.hikari.data-source-properties.host",
                () -> postgresHost());
        registry.add("spring.datasource.hikari.data-source-properties.portNumber",
                () -> Integer.toString(postgresPort()));
        registry.add("spring.datasource.hikari.data-source-properties.port",
                () -> Integer.toString(postgresPort()));
        registry.add("spring.datasource.hikari.data-source-properties.databaseName", () -> DATABASE_NAME);
        registry.add("spring.datasource.hikari.data-source-properties.database", () -> DATABASE_NAME);
        registry.add("spring.datasource.hikari.data-source-properties.dbname", () -> DATABASE_NAME);
        registry.add("spring.datasource.hikari.data-source-properties.user", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getUsername();
        });
        registry.add("spring.datasource.hikari.data-source-properties.password", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getPassword();
        });

        registry.add("spring.flyway.url", RealInfrastructureIntegrationTestBase::postgresJdbcUrl);
        registry.add("spring.flyway.user", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getUsername();
        });
        registry.add("spring.flyway.password", () -> {
            requireRunning(POSTGRES, "PostgreSQL/PostGIS");
            return POSTGRES.getPassword();
        });
        registry.add("spring.flyway.driver-class-name", () -> "org.postgresql.Driver");
        registry.add("spring.flyway.enabled", () -> true);
        registry.add("spring.flyway.clean-disabled", () -> true);
        registry.add("spring.main.allow-bean-definition-overriding", () -> false);

        registry.add("REDIS_URL", RealInfrastructureIntegrationTestBase::redisUrl);
        registry.add("REDIS_HOST", RealInfrastructureIntegrationTestBase::redisHost);
        registry.add("REDIS_PORT", () -> Integer.toString(redisPort()));
        registry.add("REDIS_PASSWORD", () -> "");
        registry.add("REDIS_SSL", () -> "false");
        registry.add("spring.data.redis.url", RealInfrastructureIntegrationTestBase::redisUrl);
        registry.add("spring.data.redis.host", RealInfrastructureIntegrationTestBase::redisHost);
        registry.add("spring.data.redis.port", () -> redisPort());
        registry.add("spring.data.redis.username", () -> "");
        registry.add("spring.data.redis.password", () -> "");
        registry.add("spring.data.redis.database", () -> REDIS_DATABASE);
        registry.add("spring.data.redis.ssl.enabled", () -> false);
        registry.add("spring.data.redis.cluster.nodes", java.util.Collections::emptyList);
        registry.add("spring.data.redis.sentinel.nodes", java.util.Collections::emptyList);
        registry.add("spring.data.redis.sentinel.username", () -> "");
        registry.add("spring.data.redis.sentinel.password", () -> "");

        registry.add("tomatolive.dispatch.worker-enabled", () -> false);
        registry.add("tomatolive.eval.actors-enabled", () -> false);
        registry.add("tomatolive.eval.actors-secret", () -> "");
        registry.add("tomatolive.ai.provider", () -> "disabled");
        registry.add("tomatolive.ai.api-key", () -> "");
        registry.add("tomatolive.ai.base-url", () -> "https://testcontainer-required.invalid/v1");
        registry.add("tomatolive.rate-limit.enabled", () -> true);
        registry.add("ADMIN_EMAIL", () -> "");
        registry.add("ADMIN_PASSWORD", () -> "");
        registry.add("tomatolive.dispatch.stream-key", () -> REDIS_NAMESPACE + ":dispatch:orders");
        registry.add("tomatolive.dispatch.consumer-group", () -> REDIS_NAMESPACE + ":dispatch-workers");
        registry.add("tomatolive.dispatch.dlq-stream-key", () -> REDIS_NAMESPACE + ":dispatch:dlq");
    }

    static String postgresJdbcUrl() {
        requireRunning(POSTGRES, "PostgreSQL/PostGIS");
        return "jdbc:postgresql://" + postgresHost() + ":" + postgresPort() + "/" + DATABASE_NAME;
    }

    static String postgresUsername() {
        requireRunning(POSTGRES, "PostgreSQL/PostGIS");
        return POSTGRES.getUsername();
    }

    static String postgresPassword() {
        requireRunning(POSTGRES, "PostgreSQL/PostGIS");
        return POSTGRES.getPassword();
    }

    private static String postgresHost() {
        requireRunning(POSTGRES, "PostgreSQL/PostGIS");
        return LOOPBACK;
    }

    private static int postgresPort() {
        requireRunning(POSTGRES, "PostgreSQL/PostGIS");
        return POSTGRES.getMappedPort(POSTGRES_PORT);
    }

    private static String redisUrl() {
        requireRunning(REDIS, "Redis");
        return "redis://" + LOOPBACK + ":" + redisPort() + "/" + REDIS_DATABASE;
    }

    static String redisHost() {
        requireRunning(REDIS, "Redis");
        return LOOPBACK;
    }

    static int redisPort() {
        requireRunning(REDIS, "Redis");
        return REDIS.getMappedPort(REDIS_PORT);
    }

    private static PostgreSQLContainer<?> createPostgresContainer() {
        PostgreSQLContainer<?> container = new PostgreSQLContainer<>(
                DockerImageName.parse(POSTGIS_IMAGE).asCompatibleSubstituteFor("postgres"))
                .withDatabaseName(DATABASE_NAME)
                .withUsername("tomatolive_it")
                .withPassword("integration-test-" + RUN_ID);
        bindExposedPortToLoopback(container, POSTGRES_PORT);
        return container;
    }

    private static GenericContainer<?> createRedisContainer() {
        GenericContainer<?> container = new GenericContainer<>(DockerImageName.parse(REDIS_IMAGE))
                .withExposedPorts(REDIS_PORT)
                .waitingFor(Wait.forListeningPort());
        bindExposedPortToLoopback(container, REDIS_PORT);
        return container;
    }

    private static void bindExposedPortToLoopback(GenericContainer<?> container, int containerPort) {
        container.withCreateContainerCmdModifier(command -> {
            Ports portBindings = new Ports();
            portBindings.bind(new ExposedPort(containerPort), Ports.Binding.bindIp(LOOPBACK));
            command.getHostConfig().withPortBindings(portBindings);
        });
    }

    private static void requireRunning(GenericContainer<?> container, String name) {
        if (!container.isRunning()) {
            throw new IllegalStateException(name + " Testcontainer is not running; refusing local-service fallback.");
        }
    }
}
