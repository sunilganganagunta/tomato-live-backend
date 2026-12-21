package com.tomatolive.support.repository;

import com.tomatolive.support.domain.DelayClassificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface DelayClassificationRepository extends JpaRepository<DelayClassificationEntity, UUID> {
    Optional<DelayClassificationEntity> findTopByOrderIdOrderByClassifiedAtDesc(UUID orderId);
}
