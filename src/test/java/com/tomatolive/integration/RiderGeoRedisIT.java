package com.tomatolive.integration;

import com.tomatolive.rider.dto.RiderDtos.NearbyRiderCandidate;
import com.tomatolive.rider.service.RiderGeoService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Tag("Layer1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@ActiveProfiles("integration-test")
@Import(IntegrationTestIsolationConfiguration.class)
class RiderGeoRedisIT extends RealInfrastructureIntegrationTestBase {

    private static final double CENTER_LAT = 12.9716;
    private static final double CENTER_LNG = 77.5946;

    @Autowired
    private RiderGeoService riderGeoService;

    private final List<UUID> insertedRiders = new ArrayList<>();

    @AfterEach
    void removeTestRiderLocations() {
        insertedRiders.forEach(riderGeoService::removeRiderGeo);
        insertedRiders.clear();
    }

    @Test
    void findsNearbyRiderFromRedisGeoAndExcludesDistantRider() {
        UUID nearbyRider = UUID.randomUUID();
        UUID distantRider = UUID.randomUUID();
        insertedRiders.add(nearbyRider);
        insertedRiders.add(distantRider);

        riderGeoService.updateRiderGeo(nearbyRider, CENTER_LAT + 0.001, CENTER_LNG + 0.001, Instant.now());
        riderGeoService.updateRiderGeo(distantRider, CENTER_LAT + 0.5, CENTER_LNG + 0.5, Instant.now());

        List<NearbyRiderCandidate> candidates =
                riderGeoService.findNearestRiders(CENTER_LAT, CENTER_LNG, 5.0);

        assertThat(candidates)
                .extracting(NearbyRiderCandidate::riderId)
                .contains(nearbyRider)
                .doesNotContain(distantRider);
        assertThat(candidates.stream()
                .filter(candidate -> candidate.riderId().equals(nearbyRider))
                .findFirst())
                .hasValueSatisfying(candidate -> assertThat(candidate.distanceKm()).isBetween(0.0, 5.0));
    }
}
