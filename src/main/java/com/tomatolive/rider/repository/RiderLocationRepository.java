package com.tomatolive.rider.repository;

import com.tomatolive.rider.domain.RiderLocationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface RiderLocationRepository extends JpaRepository<RiderLocationEntity, Long> {
    Optional<RiderLocationEntity> findTopByRiderIdOrderByRecordedAtDesc(UUID riderId);
}
