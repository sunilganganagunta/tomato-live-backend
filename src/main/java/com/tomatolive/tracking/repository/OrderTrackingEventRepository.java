package com.tomatolive.tracking.repository;

import com.tomatolive.tracking.domain.OrderTrackingEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface OrderTrackingEventRepository extends JpaRepository<OrderTrackingEventEntity, UUID> {
    List<OrderTrackingEventEntity> findByOrderIdOrderByCreatedAtAsc(UUID orderId);
}
