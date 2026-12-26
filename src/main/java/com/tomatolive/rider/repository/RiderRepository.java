package com.tomatolive.rider.repository;

import com.tomatolive.rider.domain.RiderEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface RiderRepository extends JpaRepository<RiderEntity, UUID> {

    Optional<RiderEntity> findByUserId(UUID userId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM RiderEntity r WHERE r.id = :id")
    Optional<RiderEntity> findByIdForUpdate(@Param("id") UUID id);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE RiderEntity r
               SET r.activeOrderCount = r.activeOrderCount + 1,
                   r.updatedAt = :now
             WHERE r.id = :riderId
               AND r.activeOrderCount < r.capacity
            """)
    int tryReserveCapacity(@Param("riderId") UUID riderId, @Param("now") Instant now);

    @Modifying(flushAutomatically = true)
    @Query("""
            UPDATE RiderEntity r
               SET r.activeOrderCount = CASE WHEN r.activeOrderCount > 0 THEN r.activeOrderCount - 1 ELSE 0 END,
                   r.updatedAt = :now
             WHERE r.id = :riderId
            """)
    int releaseCapacity(@Param("riderId") UUID riderId, @Param("now") Instant now);

    @Query("""
            SELECT r FROM RiderEntity r
             WHERE r.online = true
               AND r.lastSeenAt >= :cutoff
               AND r.activeOrderCount < r.capacity
               AND r.currentLat IS NOT NULL
               AND r.currentLng IS NOT NULL
            """)
    List<RiderEntity> findEligibleOnlineRiders(@Param("cutoff") Instant cutoff);

    @Query("""
            SELECT COUNT(r) FROM RiderEntity r
             WHERE r.online = true
               AND r.lastSeenAt >= :cutoff
               AND r.activeOrderCount < r.capacity
            """)
    long countAvailableOnlineRiders(@Param("cutoff") Instant cutoff);

    @Modifying
    @Query("""
            UPDATE RiderEntity r
               SET r.online = true,
                   r.lastSeenAt = :now,
                   r.lastLocationTs = :pingTs,
                   r.currentLat = :lat,
                   r.currentLng = :lng,
                   r.updatedAt = :now
             WHERE r.id = :riderId
               AND (r.lastLocationTs IS NULL OR r.lastLocationTs <= :pingTs)
            """)
    int updateRiderLocationIfFresh(@Param("riderId") UUID riderId,
                                   @Param("lat") double lat,
                                   @Param("lng") double lng,
                                   @Param("now") Instant now,
                                   @Param("pingTs") Instant pingTs);

    @Modifying
    @Query("""
            UPDATE RiderEntity r
               SET r.online = false,
                   r.updatedAt = :now
             WHERE r.online = true
               AND (r.lastSeenAt IS NULL OR r.lastSeenAt < :cutoff)
            """)
    int markStaleRidersOffline(@Param("cutoff") Instant cutoff, @Param("now") Instant now);
}
