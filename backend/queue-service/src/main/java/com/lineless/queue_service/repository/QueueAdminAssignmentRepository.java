package com.lineless.queue_service.repository;

import com.lineless.queue_service.entity.QueueAdminAssignment;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface QueueAdminAssignmentRepository extends JpaRepository<QueueAdminAssignment, UUID> {

    boolean existsByQueueId(UUID queueId);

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
            where assignment.businessId = :businessId
              and assignment.revokedAt is null
              and businessAssignment.revokedAt is null
            order by assignment.createdAt desc
            """)
    List<QueueAdminAssignment> findActiveAssignmentsByBusinessId(
            @Param("businessId") UUID businessId
    );

    @Query("""
            select assignment
            from QueueAdminAssignment assignment
            join fetch assignment.queueAdminBusinessAssignment businessAssignment
            where assignment.businessId = :businessId
            order by assignment.createdAt desc
            """)
    List<QueueAdminAssignment> findAllAssignmentsByBusinessId(
            @Param("businessId") UUID businessId
    );

    @Query("""
            select assignment
            from QueueAdminAssignment assignment
            join fetch assignment.queueAdminBusinessAssignment businessAssignment
            where assignment.queueAdminBusinessAssignmentId = :parentAssignmentId
              and assignment.revokedAt is null
              and businessAssignment.revokedAt is null
            order by assignment.createdAt desc
            """)
    List<QueueAdminAssignment> findActiveAssignmentsByParentAssignmentId(
            @Param("parentAssignmentId") UUID parentAssignmentId
    );

    @Query("""
            select assignment
            from QueueAdminAssignment assignment
            join fetch assignment.queueAdminBusinessAssignment businessAssignment
            where assignment.queueAdminBusinessAssignmentId = :parentAssignmentId
            order by assignment.createdAt desc
            """)
    List<QueueAdminAssignment> findAllAssignmentsByParentAssignmentId(
            @Param("parentAssignmentId") UUID parentAssignmentId
    );

    @Query("""
            select case when count(assignment) > 0 then true else false end
            from QueueAdminAssignment assignment
            join assignment.queueAdminBusinessAssignment businessAssignment
            where assignment.queueAdminBusinessAssignmentId = :parentAssignmentId
              and assignment.businessId = :businessId
              and assignment.queueId = :queueId
              and assignment.revokedAt is null
              and businessAssignment.revokedAt is null
            """)
    boolean existsActiveAssignmentByParentBusinessAssignmentIdAndBusinessIdAndQueueId(
            @Param("parentAssignmentId") UUID parentAssignmentId,
            @Param("businessId") UUID businessId,
            @Param("queueId") UUID queueId
    );

    @Query("""
            select assignment
            from QueueAdminAssignment assignment
            where assignment.id = :assignmentId
              and assignment.businessId = :businessId
              and assignment.queueId = :queueId
            """)
    Optional<QueueAdminAssignment> findByIdAndBusinessIdAndQueueId(
            @Param("assignmentId") UUID assignmentId,
            @Param("businessId") UUID businessId,
            @Param("queueId") UUID queueId
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
            select assignment
            from QueueAdminAssignment assignment
            where assignment.id = :assignmentId
              and assignment.businessId = :businessId
              and assignment.queueId = :queueId
            """)
    Optional<QueueAdminAssignment> findByIdAndBusinessIdAndQueueIdForUpdate(
            @Param("assignmentId") UUID assignmentId,
            @Param("businessId") UUID businessId,
            @Param("queueId") UUID queueId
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
