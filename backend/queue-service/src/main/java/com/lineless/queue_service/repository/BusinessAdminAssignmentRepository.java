package com.lineless.queue_service.repository;

import com.lineless.queue_service.entity.BusinessAdminAssignment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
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
}
