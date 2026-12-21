package com.tomatolive.payment.repository;

import com.tomatolive.payment.domain.PaymentWebhookEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PaymentWebhookEventRepository extends JpaRepository<PaymentWebhookEventEntity, UUID> {
    Optional<PaymentWebhookEventEntity> findByEventId(String eventId);
}
