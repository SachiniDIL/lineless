package com.lineless.queue_service.repository;

import com.lineless.queue_service.entity.BusinessAdminAssignment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BusinessAdminAssignmentRepository
        extends JpaRepository<BusinessAdminAssignment, UUID> {

    @Query("""
            select case when count(assignment) > 0 then true else false end
            from BusinessAdminAssignment assignment
            where assignment.adminUserId = :adminUserId
              and assignment.business.id = :businessId
              and assignment.revokedAt is null
            """)
    boolean existsActiveAssignment(
            @Param("adminUserId") UUID adminUserId,
            @Param("businessId") UUID businessId
    );

    List<BusinessAdminAssignment> findByAdminUserIdAndRevokedAtIsNull(UUID adminUserId);

    List<BusinessAdminAssignment> findByBusinessIdAndRevokedAtIsNull(UUID businessId);

    List<BusinessAdminAssignment> findByBusinessIdOrderByCreatedAtDesc(UUID businessId);

    boolean existsByBusinessId(UUID businessId);

    @Query("""
            select assignment
            from BusinessAdminAssignment assignment
            where assignment.id = :assignmentId
              and assignment.business.id = :businessId
            """)
    Optional<BusinessAdminAssignment> findByIdAndBusinessId(
            @Param("assignmentId") UUID assignmentId,
            @Param("businessId") UUID businessId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select assignment
            from BusinessAdminAssignment assignment
            where assignment.id = :assignmentId
              and assignment.business.id = :businessId
            """)
    Optional<BusinessAdminAssignment> findByIdAndBusinessIdForUpdate(
            @Param("assignmentId") UUID assignmentId,
            @Param("businessId") UUID businessId
    );
}
