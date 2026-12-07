package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.entity.QueueAdminAssignment;
import com.lineless.queue_service.entity.QueueAdminBusinessAssignment;
import com.lineless.queue_service.exception.BusinessNotFoundException;
import com.lineless.queue_service.exception.QueueNotFoundException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueAdminBusinessAssignmentRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.security.AuthenticatedUser;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.sql.SQLException;
import java.time.Clock;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AdministratorAssignmentService {

    private final BusinessRepository businessRepository;
    private final QueueRepository queueRepository;
    private final BusinessAdminAssignmentRepository businessAdminAssignmentRepository;
    private final QueueAdminBusinessAssignmentRepository queueAdminBusinessAssignmentRepository;
    private final QueueAdminAssignmentRepository queueAdminAssignmentRepository;
    private final AdministratorAuthorizationService administratorAuthorizationService;
    private final AuthenticatedUser authenticatedUser;
    private final Clock clock;

    @Transactional
    public BusinessAdminAssignment grantBusinessAdmin(UUID businessId, UUID targetUserId) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        administratorAuthorizationService.requirePlatformAdmin(authorities);
        requireId(targetUserId, "administrator user ID");

        Business business = findBusiness(businessId);
        if (businessAdminAssignmentRepository.existsActiveAssignment(
                targetUserId,
                businessId
        )) {
            throw conflict("An active Business Admin assignment already exists for this user");
        }

        BusinessAdminAssignment assignment = BeanUtils.instantiateClass(
                BusinessAdminAssignment.class
        );
        assignment.setBusiness(business);
        assignment.setAdminUserId(targetUserId);
        assignment.setCreatedByUserId(actorUserId);
        try {
            return businessAdminAssignmentRepository.saveAndFlush(assignment);
        } catch (DataIntegrityViolationException exception) {
            throw translateAssignmentConstraint(exception);
        }
    }

    @Transactional(readOnly = true)
    public List<BusinessAdminAssignment> listBusinessAdmins(
            UUID businessId,
            boolean includeRevoked
    ) {
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        administratorAuthorizationService.requirePlatformAdmin(authorities);
        findBusiness(businessId);
        return includeRevoked
                ? businessAdminAssignmentRepository.findByBusinessIdOrderByCreatedAtDesc(businessId)
                : businessAdminAssignmentRepository.findByBusinessIdAndRevokedAtIsNull(businessId);
    }

    @Transactional
    public BusinessAdminAssignment revokeBusinessAdmin(UUID businessId, UUID assignmentId) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        administratorAuthorizationService.requirePlatformAdmin(authorities);
        findBusiness(businessId);

        BusinessAdminAssignment assignment = businessAdminAssignmentRepository
                .findByIdAndBusinessIdForUpdate(requireId(assignmentId, "assignment ID"), businessId)
                .orElseThrow(() -> notFound("Business Admin assignment not found"));
        if (assignment.getRevokedAt() == null) {
            assignment.setRevokedByUserId(actorUserId);
            assignment.setRevokedAt(clock.instant());
            return businessAdminAssignmentRepository.saveAndFlush(assignment);
        }
        return assignment;
    }

    @Transactional
    public QueueAdminBusinessAssignment grantQueueAdminBusiness(
            UUID businessId,
            UUID targetUserId
    ) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        Business business = findBusiness(businessId);
        requireBusinessAdmin(actorUserId, authorities, businessId);
        requireId(targetUserId, "administrator user ID");

        if (queueAdminBusinessAssignmentRepository.existsActiveAssignment(
                targetUserId,
                businessId
        )) {
            throw conflict("An active Queue Admin business assignment already exists for this user");
        }

        QueueAdminBusinessAssignment assignment = BeanUtils.instantiateClass(
                QueueAdminBusinessAssignment.class
        );
        assignment.setBusinessId(businessId);
        assignment.setBusiness(business);
        assignment.setAdminUserId(targetUserId);
        assignment.setCreatedByUserId(actorUserId);
        try {
            return queueAdminBusinessAssignmentRepository.saveAndFlush(assignment);
        } catch (DataIntegrityViolationException exception) {
            throw translateAssignmentConstraint(exception);
        }
    }

    @Transactional(readOnly = true)
    public List<QueueAdminBusinessAssignment> listQueueAdminBusinessAssignments(
            UUID businessId,
            boolean includeRevoked
    ) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        findBusiness(businessId);
        requireBusinessAdmin(actorUserId, authorities, businessId);
        return includeRevoked
                ? queueAdminBusinessAssignmentRepository.findByBusinessIdOrderByCreatedAtDesc(
                        businessId
                )
                : queueAdminBusinessAssignmentRepository.findByBusinessIdAndRevokedAtIsNull(
                        businessId
                );
    }

    @Transactional
    public QueueAdminBusinessAssignment revokeQueueAdminBusiness(
            UUID businessId,
            UUID assignmentId
    ) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        findBusiness(businessId);
        requireBusinessAdmin(actorUserId, authorities, businessId);

        QueueAdminBusinessAssignment assignment = queueAdminBusinessAssignmentRepository
                .findByIdAndBusinessIdForUpdate(
                        requireId(assignmentId, "assignment ID"),
                        businessId
                )
                .orElseThrow(() -> notFound("Queue Admin business assignment not found"));
        if (assignment.getRevokedAt() == null) {
            assignment.setRevokedByUserId(actorUserId);
            assignment.setRevokedAt(clock.instant());
            return queueAdminBusinessAssignmentRepository.saveAndFlush(assignment);
        }
        return assignment;
    }

    @Transactional
    public QueueAdminAssignment grantQueueAdminQueue(
            UUID businessId,
            UUID queueId,
            UUID targetUserId
    ) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        findBusiness(businessId);
        requireBusinessAdmin(actorUserId, authorities, businessId);
        Queue queue = queueRepository.findByIdAndBusinessId(
                        requireId(queueId, "queue ID"),
                        businessId
                )
                .orElseThrow(() -> new QueueNotFoundException(queueId));
        requireId(targetUserId, "administrator user ID");

        QueueAdminBusinessAssignment parent = queueAdminBusinessAssignmentRepository
                .findActiveByAdminUserIdAndBusinessIdForUpdate(targetUserId, businessId)
                .orElseThrow(() -> conflict(
                        "An active Queue Admin business assignment is required before assigning a queue"
                ));
        if (queueAdminAssignmentRepository
                .existsActiveAssignmentByParentBusinessAssignmentIdAndBusinessIdAndQueueId(
                        parent.getId(), businessId, queueId
                )) {
            throw conflict("An active Queue Admin assignment already exists for this queue");
        }

        QueueAdminAssignment assignment = BeanUtils.instantiateClass(QueueAdminAssignment.class);
        assignment.setQueueAdminBusinessAssignmentId(parent.getId());
        assignment.setQueueAdminBusinessAssignment(parent);
        assignment.setBusinessId(businessId);
        assignment.setQueueId(queue.getId());
        assignment.setCreatedByUserId(actorUserId);
        try {
            return queueAdminAssignmentRepository.saveAndFlush(assignment);
        } catch (DataIntegrityViolationException exception) {
            throw translateAssignmentConstraint(exception);
        }
    }

    @Transactional(readOnly = true)
    public List<QueueAdminAssignment> listQueueAdminQueueAssignments(
            UUID businessId,
            boolean includeRevoked
    ) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        findBusiness(businessId);
        requireBusinessAdmin(actorUserId, authorities, businessId);
        return includeRevoked
                ? queueAdminAssignmentRepository.findAllAssignmentsByBusinessId(businessId)
                : queueAdminAssignmentRepository.findActiveAssignmentsByBusinessId(businessId);
    }

    @Transactional
    public QueueAdminAssignment revokeQueueAdminQueue(
            UUID businessId,
            UUID queueId,
            UUID assignmentId
    ) {
        UUID actorUserId = authenticatedUser.getUserId();
        Collection<GrantedAuthority> authorities = authenticatedUser.getAuthorities();
        findBusiness(businessId);
        requireBusinessAdmin(actorUserId, authorities, businessId);
        queueRepository.findByIdAndBusinessId(
                        requireId(queueId, "queue ID"),
                        businessId
                )
                .orElseThrow(() -> new QueueNotFoundException(queueId));

        UUID requiredAssignmentId = requireId(assignmentId, "assignment ID");
        QueueAdminAssignment initialAssignment = queueAdminAssignmentRepository
                .findByIdAndBusinessIdAndQueueId(requiredAssignmentId, businessId, queueId)
                .orElseThrow(() -> notFound("Queue Admin assignment not found"));

        QueueAdminBusinessAssignment parent = queueAdminBusinessAssignmentRepository
                .findByIdAndBusinessIdForUpdate(
                        initialAssignment.getQueueAdminBusinessAssignmentId(),
                        businessId
                )
                .orElseThrow(() -> notFound("Queue Admin business assignment not found"));
        QueueAdminAssignment assignment = queueAdminAssignmentRepository
                .findByIdAndBusinessIdAndQueueIdForUpdate(
                        requiredAssignmentId,
                        businessId,
                        queueId
                )
                .orElseThrow(() -> notFound("Queue Admin assignment not found"));

        if (!parent.getId().equals(assignment.getQueueAdminBusinessAssignmentId())) {
            throw notFound("Queue Admin assignment not found");
        }
        if (assignment.getRevokedAt() == null) {
            assignment.setRevokedByUserId(actorUserId);
            assignment.setRevokedAt(clock.instant());
            return queueAdminAssignmentRepository.saveAndFlush(assignment);
        }
        return assignment;
    }

    private Business findBusiness(UUID businessId) {
        UUID requiredBusinessId = requireId(businessId, "business ID");
        return businessRepository.findById(requiredBusinessId)
                .orElseThrow(() -> new BusinessNotFoundException(requiredBusinessId));
    }

    private void requireBusinessAdmin(
            UUID actorUserId,
            Collection<? extends GrantedAuthority> authorities,
            UUID businessId
    ) {
        administratorAuthorizationService.requireBusinessAdmin(
                actorUserId,
                authorities,
                businessId
        );
    }

    private UUID requireId(UUID id, String fieldName) {
        if (id == null) {
            throw new QueueValidationException(fieldName + " is required");
        }
        return id;
    }

    private QueueValidationException notFound(String message) {
        return new QueueValidationException(message, QueueValidationCategory.NOT_FOUND);
    }

    private QueueValidationException conflict(String message) {
        return new QueueValidationException(message, QueueValidationCategory.CONFLICT);
    }

    private RuntimeException translateAssignmentConstraint(
            DataIntegrityViolationException exception
    ) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sqlException) {
                String state = sqlException.getSQLState();
                if ("23505".equals(state) || "23514".equals(state)) {
                    return conflict("The administrator assignment conflicts with an active assignment");
                }
            }
        }
        return exception;
    }
}
