package com.tomatolive.dispatch.repository;

import com.tomatolive.dispatch.domain.OfferStatus;
import com.tomatolive.dispatch.domain.RiderOfferEntity;
import com.tomatolive.dispatch.dto.DispatchDtos.RiderOfferItem;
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

    public interface OfferLockKey {
        UUID getId();
        UUID getOrderId();
        UUID getRiderId();
    }

    @Query("""
            SELECT o.id AS id,
                   o.orderId AS orderId,
                   o.riderId AS riderId
              FROM RiderOfferEntity o
             WHERE o.id = :id
            """)
    Optional<OfferLockKey> findLockKeyById(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM RiderOfferEntity o WHERE o.id = :id")
    Optional<RiderOfferEntity> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM RiderOfferEntity o WHERE o.orderId = :orderId AND o.status = :status")
    List<RiderOfferEntity> findByOrderIdAndStatusForUpdate(@Param("orderId") UUID orderId, @Param("status") OfferStatus status);

    List<RiderOfferEntity> findByRiderIdAndStatusAndExpiresAtAfterOrderByOfferedAtDesc(
            UUID riderId, OfferStatus status, Instant now);

    @Query("""
            SELECT new com.tomatolive.dispatch.dto.DispatchDtos$RiderOfferItem(
                o.id, o.orderId, o.expiresAt, o.distanceKm
            )
              FROM RiderOfferEntity o
             WHERE o.riderId = :riderId
               AND o.status = :status
               AND o.expiresAt > :now
             ORDER BY o.offeredAt DESC
            """)
    List<RiderOfferItem> findActiveOfferItems(@Param("riderId") UUID riderId,
                                              @Param("status") OfferStatus status,
                                              @Param("now") Instant now);

    List<RiderOfferEntity> findByOrderId(UUID orderId);

    boolean existsByOrderIdAndStatus(UUID orderId, OfferStatus status);

    @Query("SELECT o.riderId FROM RiderOfferEntity o WHERE o.orderId = :orderId AND o.status IN ('REJECTED', 'EXPIRED', 'SUPERSEDED')")
    List<UUID> findExcludedRiderIdsForOrder(@Param("orderId") UUID orderId);

    @Query("""
            SELECT o.id AS id,
                   o.orderId AS orderId,
                   o.riderId AS riderId
              FROM RiderOfferEntity o
             WHERE o.status = com.tomatolive.dispatch.domain.OfferStatus.PENDING
               AND o.expiresAt <= :now
             ORDER BY o.expiresAt ASC
            """)
    List<OfferLockKey> findExpiredPendingOfferKeys(@Param("now") Instant now, Pageable pageable);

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
