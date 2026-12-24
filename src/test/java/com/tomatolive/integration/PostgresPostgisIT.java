package com.tomatolive.integration;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("Layer1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("integration-test")
@Import(IntegrationTestIsolationConfiguration.class)
class PostgresPostgisIT extends RealInfrastructureIntegrationTestBase {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Flyway flyway;

    @Test
    void migratedPostgisDatabaseConnectsAndValidatesApplicationSchema() {
        assertThat(jdbcTemplate.queryForObject("SELECT 1", Integer.class)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject("SELECT current_database()", String.class))
                .startsWith("tomatolive_it_");

        Boolean migrationSucceeded = jdbcTemplate.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '1'", Boolean.class);
        assertThat(migrationSucceeded).isTrue();
        Boolean pricingMigrationSucceeded = jdbcTemplate.queryForObject(
                "SELECT success FROM flyway_schema_history WHERE version = '2'", Boolean.class);
        assertThat(pricingMigrationSucceeded).isTrue();
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("2");

        assertThat(jdbcTemplate.queryForObject(
                "SELECT extversion FROM pg_extension WHERE extname = 'postgis'", String.class))
                .isNotBlank();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT ST_DWithin("
                        + "ST_SetSRID(ST_MakePoint(0, 0), 4326)::geography, "
                        + "ST_SetSRID(ST_MakePoint(0.01, 0), 4326)::geography, 2000)",
                Boolean.class))
                .isTrue();

        List<String> tableRows = jdbcTemplate.queryForList(
                "SELECT table_name FROM information_schema.tables "
                        + "WHERE table_schema = 'public' "
                        + "AND table_name IN ('users', 'riders', 'restaurants', 'orders', "
                        + "'dispatch_jobs', 'menu_items')",
                String.class);
        Set<String> tables = new HashSet<>(tableRows);
        assertThat(tables).contains("users", "riders", "restaurants", "orders", "dispatch_jobs", "menu_items");

        List<String> spatialIndexes = jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes "
                        + "WHERE schemaname = 'public' "
                        + "AND indexname IN ('idx_riders_geog', 'idx_restaurants_geog')",
                String.class);
        assertThat(spatialIndexes).containsExactlyInAnyOrder("idx_riders_geog", "idx_restaurants_geog");
    }
}
