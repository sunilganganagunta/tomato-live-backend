package com.tomatolive.dispatch.repository;

import com.tomatolive.dispatch.domain.RiderAssignmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RiderAssignmentRepository extends JpaRepository<RiderAssignmentEntity, UUID> {
    Optional<RiderAssignmentEntity> findByOrderIdAndActiveTrue(UUID orderId);
    List<RiderAssignmentEntity> findByRiderIdAndActiveTrue(UUID riderId);
    long countByRiderIdAndActiveTrue(UUID riderId);
}
