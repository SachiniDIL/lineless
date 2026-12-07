package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.BusinessInUseException;
import com.lineless.queue_service.exception.BusinessNotFoundException;
import com.lineless.queue_service.exception.BusinessValidationException;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueAdminBusinessAssignmentRepository;
import com.lineless.queue_service.repository.QueueRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.hibernate.exception.ConstraintViolationException;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.ZoneId;
import java.time.zone.ZoneRulesException;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BusinessService {

    private final BusinessRepository businessRepository;
    private final QueueRepository queueRepository;
    private final BusinessAdminAssignmentRepository businessAdminAssignmentRepository;
    private final QueueAdminBusinessAssignmentRepository queueAdminBusinessAssignmentRepository;
    private final AdministratorAuthorizationService administratorAuthorizationService;

    @Transactional
    public Business createBusiness(
            UUID ownerUserId,
            Collection<? extends GrantedAuthority> authorities,
            String name,
            String description,
            String category,
            String address,
            String phone,
            String timezone,
            boolean isPublic
    ) {
        administratorAuthorizationService.requirePlatformAdmin(authorities);
        validateOwner(ownerUserId);
        validateName(name);
        validateOptionalText(category, "category", 100);
        validateOptionalText(phone, "phone", 50);

        String resolvedTimezone = resolveTimezone(timezone);

        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(ownerUserId);
        business.setName(name.trim());
        business.setDescription(normalizeOptional(description));
        business.setCategory(normalizeOptional(category));
        business.setAddress(normalizeOptional(address));
        business.setPhone(normalizeOptional(phone));
        business.setTimezone(resolvedTimezone);
        business.setPublic(true);

        return businessRepository.save(business);
    }

    @Transactional
    public Business updateBusiness(
            UUID businessId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities,
            String name,
            String description,
            String category,
            String address,
            String phone,
            String timezone,
            Boolean isPublic
    ) {
        validateOwner(actingUserId);
        validateName(name);
        validateOptionalText(category, "category", 100);
        validateOptionalText(phone, "phone", 50);

        Business business = businessRepository.findById(requireId(businessId, "business ID"))
                .orElseThrow(() -> new BusinessNotFoundException(businessId));
        administratorAuthorizationService.requireBusinessManagement(
                actingUserId,
                authorities,
                businessId
        );

        business.setName(name.trim());
        business.setDescription(normalizeOptional(description));
        business.setCategory(normalizeOptional(category));
        business.setAddress(normalizeOptional(address));
        business.setPhone(normalizeOptional(phone));
        business.setTimezone(resolveTimezone(timezone));
        business.setPublic(true);

        return businessRepository.save(business);
    }

    @Transactional(readOnly = true)
    public Business getBusinessVisibleToUser(UUID businessId, UUID userId) {
        return businessRepository.findById(requireId(businessId, "business ID"))
                .orElseThrow(() -> new BusinessNotFoundException(businessId));
    }

    @Transactional(readOnly = true)
    public List<Business> getBusinessesByOwner(
            UUID userId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        validateOwner(userId);
        administratorAuthorizationService.requireBusinessAdminRole(authorities);

        List<BusinessAdminAssignment> assignments = businessAdminAssignmentRepository
                .findByAdminUserIdAndRevokedAtIsNull(userId);
        if (assignments.isEmpty()) {
            throw new BusinessAccessDeniedException();
        }

        return assignments.stream()
                .map(BusinessAdminAssignment::getBusiness)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<Business> getPublicBusinesses() {
        return businessRepository.findAll();
    }

    @Transactional
    public void deleteBusiness(
            UUID businessId,
            UUID actingUserId,
            Collection<? extends GrantedAuthority> authorities
    ) {
        validateOwner(actingUserId);
        administratorAuthorizationService.requirePlatformAdmin(authorities);

        Business business = businessRepository.findById(requireId(businessId, "business ID"))
                .orElseThrow(() -> new BusinessNotFoundException(businessId));

        if (queueRepository.existsByBusinessId(business.getId())) {
            throw new BusinessInUseException(business.getId());
        }
        if (businessAdminAssignmentRepository.existsByBusinessId(business.getId())
                || queueAdminBusinessAssignmentRepository.existsByBusinessId(business.getId())) {
            throw new BusinessInUseException(business.getId());
        }

        try {
            businessRepository.delete(business);
            businessRepository.flush();
        } catch (DataIntegrityViolationException exception) {
            if (isAssignmentReferenceConflict(exception)) {
                throw new BusinessInUseException(business.getId());
            }
            throw exception;
        }
    }

    private void validateOwner(UUID ownerUserId) {
        requireId(ownerUserId, "owner user ID");
    }

    private UUID requireId(UUID id, String fieldName) {
        if (id == null) {
            throw new BusinessValidationException(fieldName + " is required");
        }
        return id;
    }

    private boolean isAssignmentReferenceConflict(DataIntegrityViolationException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException constraintViolation
                    && List.of(
                            "fk_business_admin_assignments_business",
                            "fk_queue_admin_business_assignments_business",
                            "fk_queue_admin_assignments_business"
                    ).contains(constraintViolation.getConstraintName())) {
                return true;
            }
        }
        return false;
    }

    private void validateName(String name) {
        if (name == null || name.isBlank()) {
            throw new BusinessValidationException("Business name is required");
        }
        if (name.trim().length() > 255) {
            throw new BusinessValidationException("Business name must be at most 255 characters");
        }
    }

    private void validateOptionalText(String value, String fieldName, int maxLength) {
        if (value != null && value.trim().length() > maxLength) {
            throw new BusinessValidationException(
                    fieldName + " must be at most " + maxLength + " characters"
            );
        }
    }

    private String resolveTimezone(String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return "Asia/Colombo";
        }

        String normalized = timezone.trim();
        if (normalized.length() > 50) {
            throw new BusinessValidationException("Timezone must be at most 50 characters");
        }

        try {
            ZoneId.of(normalized);
        } catch (ZoneRulesException exception) {
            throw new BusinessValidationException(
                    "Invalid timezone ID: " + normalized
            );
        }

        return normalized;
    }

    private String normalizeOptional(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }
}
