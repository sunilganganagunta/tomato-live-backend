package com.tomatolive.order.repository;

import com.tomatolive.order.domain.IdempotencyRecordEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface IdempotencyRecordRepository extends JpaRepository<IdempotencyRecordEntity, UUID> {
    Optional<IdempotencyRecordEntity> findByCustomerIdAndIdempotencyKey(UUID customerId, String idempotencyKey);
}
