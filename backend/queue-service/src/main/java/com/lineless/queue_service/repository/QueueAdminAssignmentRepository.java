package com.lineless.queue_service.repository;

import com.lineless.queue_service.entity.QueueAdminAssignment;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface QueueAdminAssignmentRepository extends JpaRepository<QueueAdminAssignment, UUID> {

    @Query("""
            select case when count(assignment) > 0 then true else false end
            from QueueAdminAssignment assignment
            join assignment.queueAdminBusinessAssignment businessAssignment
            where businessAssignment.adminUserId = :adminUserId
              and businessAssignment.business.id = :businessId
              and businessAssignment.revokedAt is null
              and assignment.businessId = :businessId
              and assignment.queueId = :queueId
              and assignment.revokedAt is null
            """)
    boolean existsActiveAssignment(
            @Param("adminUserId") UUID adminUserId,
            @Param("businessId") UUID businessId,
            @Param("queueId") UUID queueId
    );

    @Query("""
            select distinct assignment.queueId
            from QueueAdminAssignment assignment
            join assignment.queueAdminBusinessAssignment businessAssignment
            where businessAssignment.adminUserId = :adminUserId
              and businessAssignment.business.id = :businessId
              and businessAssignment.revokedAt is null
              and assignment.businessId = :businessId
              and assignment.revokedAt is null
            """)
    List<UUID> findActiveQueueIdsForUserAndBusiness(
            @Param("adminUserId") UUID adminUserId,
            @Param("businessId") UUID businessId
    );

    @Query("""
            select assignment
            from QueueAdminAssignment assignment
            join fetch assignment.queueAdminBusinessAssignment businessAssignment
            where businessAssignment.adminUserId = :adminUserId
              and businessAssignment.revokedAt is null
              and assignment.revokedAt is null
            """)
    List<QueueAdminAssignment> findActiveAssignmentsForUser(
            @Param("adminUserId") UUID adminUserId
    );
}
