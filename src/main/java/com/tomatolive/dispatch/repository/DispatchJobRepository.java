package com.tomatolive.dispatch.repository;

import com.tomatolive.dispatch.domain.DispatchJobEntity;
import com.tomatolive.dispatch.domain.DispatchJobStatus;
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

public interface DispatchJobRepository extends JpaRepository<DispatchJobEntity, UUID> {

    Optional<DispatchJobEntity> findByOrderId(UUID orderId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT j FROM DispatchJobEntity j WHERE j.orderId = :orderId")
    Optional<DispatchJobEntity> findByOrderIdForUpdate(@Param("orderId") UUID orderId);

    @Query("""
            SELECT j FROM DispatchJobEntity j
             WHERE j.status IN :statuses
               AND (j.nextRetryAt IS NULL OR j.nextRetryAt <= :now)
             ORDER BY j.updatedAt ASC
            """)
    List<DispatchJobEntity> findDueRetryJobs(@Param("statuses") List<DispatchJobStatus> statuses,
                                             @Param("now") Instant now,
                                             Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("""
            SELECT j FROM DispatchJobEntity j
             WHERE j.status IN :statuses
               AND (j.nextRetryAt IS NULL OR j.nextRetryAt <= :now)
             ORDER BY j.updatedAt ASC
            """)
    List<DispatchJobEntity> findDueRetryJobsForUpdate(@Param("statuses") List<DispatchJobStatus> statuses,
                                                      @Param("now") Instant now,
                                                      Pageable pageable);
}
