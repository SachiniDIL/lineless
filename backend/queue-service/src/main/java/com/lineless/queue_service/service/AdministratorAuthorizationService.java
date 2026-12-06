package com.lineless.queue_service.service;

import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AdministratorAuthorizationService {

    private static final String ROLE_ADMIN = "ROLE_ADMIN";
    private static final String ROLE_BUSINESS_ADMIN = "ROLE_BUSINESS_ADMIN";
    private static final String ROLE_QUEUE_ADMIN = "ROLE_QUEUE_ADMIN";

    private final BusinessAdminAssignmentRepository businessAdminAssignmentRepository;
    private final QueueAdminAssignmentRepository queueAdminAssignmentRepository;

    public void requireBusinessAdmin(
            UUID userId,
            Collection<? extends GrantedAuthority> authorities,
            UUID businessId
    ) {
        requireBusinessAdminRole(authorities);
        if (!businessAdminAssignmentRepository.existsActiveAssignment(userId, businessId)) {
            throw new BusinessAccessDeniedException(businessId);
        }
    }

    public void requireBusinessAdminRole(
            Collection<? extends GrantedAuthority> authorities
    ) {
        if (!hasAuthority(authorities, ROLE_BUSINESS_ADMIN)) {
            throw new BusinessAccessDeniedException();
        }
    }

    public void requireQueueAdminRole(
            Collection<? extends GrantedAuthority> authorities
    ) {
        if (!hasAuthority(authorities, ROLE_QUEUE_ADMIN)) {
            throw new BusinessAccessDeniedException();
        }
    }

    public void requireQueueAdmin(
            UUID userId,
            Collection<? extends GrantedAuthority> authorities,
            UUID businessId,
            UUID queueId
    ) {
        if (!hasAuthority(authorities, ROLE_QUEUE_ADMIN)
                || !queueAdminAssignmentRepository.existsActiveAssignment(userId, businessId, queueId)) {
            throw new QueueAccessDeniedException(queueId);
        }
    }

    public void requireBusinessManagement(
            UUID userId,
            Collection<? extends GrantedAuthority> authorities,
            UUID businessId
    ) {
        requireBusinessAdmin(userId, authorities, businessId);
    }

    public void requireQueueManagement(
            UUID userId,
            Collection<? extends GrantedAuthority> authorities,
            UUID businessId,
            UUID queueId
    ) {
        if (hasAuthority(authorities, ROLE_BUSINESS_ADMIN)
                && businessAdminAssignmentRepository.existsActiveAssignment(userId, businessId)) {
            return;
        }

        if (hasAuthority(authorities, ROLE_QUEUE_ADMIN)
                && queueAdminAssignmentRepository.existsActiveAssignment(userId, businessId, queueId)) {
            return;
        }

        throw new QueueAccessDeniedException(queueId);
    }

    public void requirePlatformAdmin(Collection<? extends GrantedAuthority> authorities) {
        if (!hasAuthority(authorities, ROLE_ADMIN)) {
            throw new QueueValidationException(
                    "User is not authorized to perform this platform operation",
                    QueueValidationCategory.FORBIDDEN
            );
        }
    }

    private boolean hasAuthority(
            Collection<? extends GrantedAuthority> authorities,
            String expectedAuthority
    ) {
        return authorities != null
                && authorities.stream()
                .anyMatch(authority -> expectedAuthority.equals(authority.getAuthority()));
    }
}
