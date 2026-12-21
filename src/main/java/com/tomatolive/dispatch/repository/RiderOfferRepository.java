package com.tomatolive.dispatch.repository;

import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RiderOfferRepository extends JpaRepository<RiderOfferEntity, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM RiderOfferEntity o WHERE o.id = :id")
    Optional<RiderOfferEntity> findByIdForUpdate(@Param("id") UUID id);

    List<RiderOfferEntity> findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtDesc(
            UUID riderId, OfferStatus status, Instant now);

    List<RiderOfferEntity> findByOrderId(UUID orderId);

    boolean existsByOrderIdAndStatus(UUID orderId, OfferStatus status);

    @Query("SELECT o.riderId FROM RiderOfferEntity o WHERE o.orderId = :orderId AND o.status IN ('REJECTED', 'EXPIRED', 'SUPERSEDED')")
    List<UUID> findExcludedRiderIdsForOrder(@Param("orderId") UUID orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
            SELECT o FROM RiderOfferEntity o
             WHERE o.status = com.tomatolive.dispatch.domain.OfferStatus.PENDING
               AND o.expiresAt <= :now
             ORDER BY o.expiresAt ASC
            """)
    List<RiderOfferEntity> findExpiredPendingOffersForUpdate(@Param("now") Instant now, Pageable pageable);

    @Query("""
            SELECT o FROM RiderOfferEntity o
             WHERE o.status = com.tomatolive.dispatch.domain.OfferStatus.PENDING
               AND o.riderId = :riderId
            """)
    List<RiderOfferEntity> findPendingOffersForRider(@Param("riderId") UUID riderId);

    @Query("""
            SELECT o.riderId, COUNT(o) FROM RiderOfferEntity o
             WHERE o.status = com.tomatolive.dispatch.domain.OfferStatus.PENDING
               AND o.expiresAt > :now
               AND o.riderId IN :riderIds
             GROUP BY o.riderId
            """)
    List<Object[]> countActivePendingOffersByRider(@Param("riderIds") List<UUID> riderIds, @Param("now") Instant now);
}
