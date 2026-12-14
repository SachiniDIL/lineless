package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.BusinessAdminAssignment;
import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.BusinessInUseException;
import com.lineless.queue_service.exception.BusinessNotFoundException;
import com.lineless.queue_service.exception.BusinessValidationException;
import com.lineless.queue_service.exception.QueueValidationCategory;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.BeanUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BusinessServiceTest {

    @Mock
    private BusinessRepository businessRepository;

    @Mock
    private QueueRepository queueRepository;

    @Mock
    private BusinessAdminAssignmentRepository businessAdminAssignmentRepository;

    @Mock
    private QueueAdminAssignmentRepository queueAdminAssignmentRepository;

    @Mock
    private com.lineless.queue_service.repository.QueueAdminBusinessAssignmentRepository
            queueAdminBusinessAssignmentRepository;

    private BusinessService businessService;

    @BeforeEach
    void setUp() {
        businessService = new BusinessService(
                businessRepository,
                queueRepository,
                businessAdminAssignmentRepository,
                queueAdminBusinessAssignmentRepository,
                new AdministratorAuthorizationService(
                        businessAdminAssignmentRepository,
                        queueAdminAssignmentRepository
                )
        );
    }

    @Test
    void shouldCreateBusinessAsPublicEvenWhenRequestMarksItPrivate() {
        UUID ownerId = UUID.randomUUID();

        when(businessRepository.save(any(Business.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Business created = businessService.createBusiness(
                ownerId,
                authorities("ROLE_ADMIN"),
                "  Main Business  ",
                "Description",
                "RETAIL",
                "Address",
                "123456",
                "Asia/Colombo");

        assertThat(created.getCreatedByUserId()).isEqualTo(ownerId);
        assertThat(created.getName()).isEqualTo("Main Business");
        assertThat(created.isPublic()).isTrue();
        assertThat(created.getTimezone()).isEqualTo("Asia/Colombo");
    }

    @Test
    void shouldDenyBusinessCreationWithoutPlatformAdminAuthority() {
        assertCreateDenied(authorities("ROLE_BUSINESS_ADMIN"));
        assertCreateDenied(authorities("ROLE_QUEUE_ADMIN"));
        assertCreateDenied(authorities("ROLE_USER"));
        assertCreateDenied(null);
        assertCreateDenied(List.of());

        verify(businessRepository, never()).save(any());
    }

    @Test
    void shouldRejectCreationWithoutName() {
        assertThatThrownBy(() ->
                businessService.createBusiness(
                        UUID.randomUUID(),
                        authorities("ROLE_ADMIN"),
                        " ",
                        null,
                        null,
                        null,
                        null,
                        null))
                .isInstanceOf(BusinessValidationException.class);

        verify(businessRepository, never()).save(any());
    }

    @Test
    void shouldRejectInvalidTimezone() {
        assertThatThrownBy(() ->
                businessService.createBusiness(
                        UUID.randomUUID(),
                        authorities("ROLE_ADMIN"),
                        "Timezone Business",
                        null,
                        null,
                        null,
                        null,
                        "Not/A_Timezone"))
                .isInstanceOf(BusinessValidationException.class)
                .hasMessageContaining("Invalid timezone ID");

        verify(businessRepository, never()).save(any());
    }

    @Test
    void shouldUpdateBusinessForAssignedBusinessAdmin() {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(ownerId, "Old Name");

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(ownerId, businessId))
                .thenReturn(true);
        when(businessRepository.save(any(Business.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Business updated = businessService.updateBusiness(
                businessId,
                ownerId,
                authorities("ROLE_USER"),
                "New Name",
                "New Description",
                "FOOD",
                "New Address",
                "987654",
                "Asia/Colombo");

        assertThat(updated.getName()).isEqualTo("New Name");
        assertThat(updated.getDescription()).isEqualTo("New Description");
        assertThat(updated.isPublic()).isTrue();
        assertThat(updated.getCreatedByUserId()).isEqualTo(ownerId);
    }

    @Test
    void shouldRejectUpdateByCreatorWithoutBusinessAdminAssignment() {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(ownerId, "Business");

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));

        assertThatThrownBy(() ->
                businessService.updateBusiness(
                        businessId,
                        ownerId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Changed",
                        null,
                        null,
                        null,
                        null,
                        null))
                .isInstanceOf(BusinessAccessDeniedException.class);

        verify(businessRepository, never()).save(any());
    }

    @Test
    void shouldAllowUserWithActiveBusinessAdminAssignmentToUpdate() {
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Business");
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(userId, businessId))
                .thenReturn(true);
        when(businessRepository.save(any(Business.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Business updated = businessService.updateBusiness(
                businessId,
                userId,
                authorities("ROLE_USER"),
                "Changed", null, null, null, null, null);

        assertThat(updated.getName()).isEqualTo("Changed");
        verify(businessAdminAssignmentRepository).existsActiveAssignment(userId, businessId);
    }

    @Test
    void shouldRejectPlatformAdminUpdateWithoutBusinessAdminAssignment() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(adminId, "Created Business");
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(false);

        assertThatThrownBy(() -> businessService.updateBusiness(
                businessId,
                adminId,
                authorities("ROLE_ADMIN"),
                "Changed", null, null, null, null, null)).isInstanceOf(BusinessAccessDeniedException.class);

        verify(businessAdminAssignmentRepository).existsActiveAssignment(adminId, businessId);
        verify(businessRepository, never()).save(any());
    }

    @Test
    void shouldRejectUpdateWhenBusinessAdminAssignmentIsRevoked() {
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Business");
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(userId, businessId))
                .thenReturn(false);

        assertThatThrownBy(() -> businessService.updateBusiness(
                businessId,
                userId,
                authorities("ROLE_BUSINESS_ADMIN"),
                "Changed", null, null, null, null, null)).isInstanceOf(BusinessAccessDeniedException.class);

        verify(businessRepository, never()).save(any());
    }

    @Test
    void shouldReturnBusinessRegardlessOfItsPublicFlag() {
        UUID ownerId = UUID.randomUUID();
        UUID privateBusinessId = UUID.randomUUID();
        Business privateBusiness = createBusiness(ownerId, "Private");
        privateBusiness.setId(privateBusinessId);
        privateBusiness.setPublic(false);
        Business publicBusiness = createBusiness(ownerId, "Public");
        publicBusiness.setId(UUID.randomUUID());
        publicBusiness.setPublic(true);
        when(businessRepository.findById(privateBusinessId))
                .thenReturn(Optional.of(privateBusiness));
        when(businessRepository.findById(publicBusiness.getId()))
                .thenReturn(Optional.of(publicBusiness));

        assertThat(businessService.getBusinessVisibleToUser(privateBusinessId))
                .isSameAs(privateBusiness);
        assertThat(businessService.getBusinessVisibleToUser(publicBusiness.getId()))
                .isSameAs(publicBusiness);
    }

    @Test
    void shouldReturnNotFoundForMissingBusiness() {
        UUID missingBusinessId = UUID.randomUUID();
        when(businessRepository.findById(missingBusinessId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> businessService.getBusinessVisibleToUser(
                missingBusinessId)).isInstanceOf(BusinessNotFoundException.class);
    }

    @Test
    void shouldListBusinessesForActiveBusinessAdminAssignments() {
        UUID adminId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Assigned Business");
        when(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(adminId))
                .thenReturn(List.of(createBusinessAdminAssignment(adminId, business, null)));

        assertThat(businessService.getBusinessesByOwner(
                adminId, authorities("ROLE_USER")
        )).containsExactly(business);

        verify(businessAdminAssignmentRepository)
                .findByAdminUserIdAndRevokedAtIsNull(adminId);
        verify(businessRepository, never()).findByCreatedByUserId(adminId);
    }

    @Test
    void shouldListAssignedBusinessesForAdminRoleFromActiveAssignments() {
        UUID adminId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Assigned Business");
        when(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(adminId))
                .thenReturn(List.of(createBusinessAdminAssignment(adminId, business, null)));

        assertThat(businessService.getBusinessesByOwner(
                adminId, authorities("ROLE_ADMIN")
        )).containsExactly(business);
    }

    @Test
    void shouldDenyListingWhenBusinessAdminHasNoActiveAssignments() {
        UUID adminId = UUID.randomUUID();
        when(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(adminId))
                .thenReturn(List.of());

        assertThatThrownBy(() -> businessService.getBusinessesByOwner(
                adminId, authorities("ROLE_USER")
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldNotListBusinessCreatedByUserWithoutActiveAssignment() {
        UUID creatorId = UUID.randomUUID();
        Business createdBusiness = createBusiness(creatorId, "Created Only");
        org.mockito.Mockito.lenient().when(businessRepository.findByCreatedByUserId(creatorId))
                .thenReturn(List.of(createdBusiness));
        when(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(creatorId))
                .thenReturn(List.of());

        assertThatThrownBy(() -> businessService.getBusinessesByOwner(
                creatorId, authorities("ROLE_USER")
        )).isInstanceOf(BusinessAccessDeniedException.class);

        verify(businessRepository, never()).findByCreatedByUserId(creatorId);
    }

    @Test
    void shouldExcludeRevokedAssignmentsFromBusinessAdminListing() {
        UUID adminId = UUID.randomUUID();
        Business activeBusiness = createBusiness(UUID.randomUUID(), "Active Assignment");
        Business revokedBusiness = createBusiness(UUID.randomUUID(), "Revoked Assignment");
        BusinessAdminAssignment active = createBusinessAdminAssignment(adminId, activeBusiness, null);
        BusinessAdminAssignment revoked = createBusinessAdminAssignment(
                adminId, revokedBusiness, java.time.Instant.now()
        );
        when(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(adminId))
                .thenReturn(List.of(active));

        assertThat(businessService.getBusinessesByOwner(
                adminId, authorities("ROLE_USER")
        )).containsExactly(activeBusiness)
                .doesNotContain(revoked.getBusiness());
    }

    @Test
    void shouldDenyBusinessMineListingForUserOrAdminWithoutActiveAssignment() {
        UUID userId = UUID.randomUUID();
        when(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(userId))
                .thenReturn(List.of());
        for (String role : List.of("ROLE_ADMIN", "ROLE_USER")) {
            assertThatThrownBy(() -> businessService.getBusinessesByOwner(
                    userId, authorities(role)
            )).isInstanceOf(BusinessAccessDeniedException.class);
        }

        verify(businessAdminAssignmentRepository, times(2))
                .findByAdminUserIdAndRevokedAtIsNull(userId);
    }

    @Test
    void shouldOnlyReturnBusinessesAssignedToTheRequestedUser() {
        UUID userId = UUID.randomUUID();
        UUID otherUserId = UUID.randomUUID();
        Business ownBusiness = createBusiness(UUID.randomUUID(), "Own Assignment");
        when(businessAdminAssignmentRepository.findByAdminUserIdAndRevokedAtIsNull(userId))
                .thenReturn(List.of(createBusinessAdminAssignment(userId, ownBusiness, null)));

        assertThat(businessService.getBusinessesByOwner(
                userId, authorities("ROLE_USER")
        )).containsExactly(ownBusiness)
                .doesNotContain(createBusiness(UUID.randomUUID(), "Other User Business"));
        verify(businessAdminAssignmentRepository)
                .findByAdminUserIdAndRevokedAtIsNull(userId);
        verify(businessAdminAssignmentRepository, never())
                .findByAdminUserIdAndRevokedAtIsNull(otherUserId);
    }

    @Test
    void shouldListAllBusinessesRegardlessOfPublicFlag() {
        Business publicBusiness = createBusiness(UUID.randomUUID(), "Public One");
        Business legacyPrivateBusiness = createBusiness(UUID.randomUUID(), "Legacy Private");
        legacyPrivateBusiness.setPublic(false);
        List<Business> businesses = List.of(
                publicBusiness,
                legacyPrivateBusiness
        );

        when(businessRepository.findAll())
                .thenReturn(businesses);

        assertThat(businessService.getPublicBusinesses())
                .containsExactlyElementsOf(businesses);
    }

    @Test
    void shouldRejectBusinessAdminDeletionEvenWithActiveAssignment() {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        org.mockito.Mockito.lenient()
                .when(businessAdminAssignmentRepository.existsActiveAssignment(ownerId, businessId))
                .thenReturn(true);

        assertThatThrownBy(() ->
                businessService.deleteBusiness(
                        businessId, ownerId, authorities("ROLE_BUSINESS_ADMIN")
                ))
                .isInstanceOf(QueueValidationException.class)
                .extracting("category")
                .isEqualTo(QueueValidationCategory.FORBIDDEN);

        verifyNoBusinessOrQueueLookup();
        verify(businessRepository, never()).delete(any());
    }

    @Test
    void shouldNotAllowCreatorToDeleteBusinessWithoutPlatformAdminRole() {
        UUID creatorId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();

        assertThatThrownBy(() -> businessService.deleteBusiness(
                businessId, creatorId, authorities("ROLE_USER")
        )).isInstanceOf(QueueValidationException.class);

        verifyNoBusinessOrQueueLookup();
        verify(businessRepository, never()).delete(any());
    }

    @Test
    void shouldRejectDeletionWhenBusinessHasQueues() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Business");
        business.setId(businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(queueRepository.existsByBusinessId(businessId))
                .thenReturn(true);

        assertThatThrownBy(() ->
                businessService.deleteBusiness(
                        businessId, adminId, authorities("ROLE_ADMIN")
                ))
                .isInstanceOf(BusinessInUseException.class);

        verify(businessRepository, never()).delete(any());
    }

    @Test
    void shouldAllowPlatformAdminToDeleteBusinessCreatedByAnotherUser() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Business");
        business.setId(businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(queueRepository.existsByBusinessId(businessId))
                .thenReturn(false);
        when(businessAdminAssignmentRepository.existsByBusinessId(businessId)).thenReturn(false);
        when(queueAdminBusinessAssignmentRepository.existsByBusinessId(businessId)).thenReturn(false);

        businessService.deleteBusiness(businessId, adminId, authorities("ROLE_ADMIN"));

        verify(businessRepository).delete(business);
    }

    @Test
    void shouldRejectBusinessDeletionWhenAnyAssignmentHistoryReferencesBusiness() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Business");
        business.setId(businessId);
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueRepository.existsByBusinessId(businessId)).thenReturn(false);
        when(businessAdminAssignmentRepository.existsByBusinessId(businessId)).thenReturn(true);

        assertThatThrownBy(() -> businessService.deleteBusiness(
                businessId, adminId, authorities("ROLE_ADMIN")))
                .isInstanceOf(BusinessInUseException.class);
        verify(businessRepository, never()).delete(any());
    }

    @Test
    void shouldNotTranslateUnrelatedBusinessDeleteIntegrityFailures() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Business");
        business.setId(businessId);
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueRepository.existsByBusinessId(businessId)).thenReturn(false);
        when(businessAdminAssignmentRepository.existsByBusinessId(businessId)).thenReturn(false);
        when(queueAdminBusinessAssignmentRepository.existsByBusinessId(businessId)).thenReturn(false);
        org.mockito.Mockito.doThrow(new DataIntegrityViolationException("unrelated"))
                .when(businessRepository).flush();

        assertThatThrownBy(() -> businessService.deleteBusiness(
                businessId, adminId, authorities("ROLE_ADMIN")))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void shouldTranslateOnlyBusinessAssignmentForeignKeyViolations() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), "Business");
        business.setId(businessId);
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueRepository.existsByBusinessId(businessId)).thenReturn(false);
        when(businessAdminAssignmentRepository.existsByBusinessId(businessId)).thenReturn(false);
        when(queueAdminBusinessAssignmentRepository.existsByBusinessId(businessId)).thenReturn(false);
        String constraint = "fk_queue_admin_business_assignments_business";
        org.hibernate.exception.ConstraintViolationException violation =
                new org.hibernate.exception.ConstraintViolationException(
                        "assignment reference", new SQLException("foreign key"), constraint);
        org.mockito.Mockito.doThrow(new DataIntegrityViolationException("delete conflict", violation))
                .when(businessRepository).flush();

        assertThatThrownBy(() -> businessService.deleteBusiness(
                businessId, adminId, authorities("ROLE_ADMIN")))
                .isInstanceOf(BusinessInUseException.class);
    }

    private void verifyNoBusinessOrQueueLookup() {
        verify(businessRepository, never()).findById(any());
        verify(queueRepository, never()).existsByBusinessId(any());
    }

    private void assertCreateDenied(Collection<? extends GrantedAuthority> authorities) {
        assertThatThrownBy(() -> businessService.createBusiness(
                UUID.randomUUID(),
                authorities,
                "Business",
                null,
                null,
                null,
                null,
                null)).isInstanceOf(QueueValidationException.class)
                .hasMessage("User is not authorized to perform this platform operation")
                .hasFieldOrPropertyWithValue("category", QueueValidationCategory.FORBIDDEN);
    }

    private Collection<GrantedAuthority> authorities(String... roles) {
        return java.util.Arrays.stream(roles)
                .map(SimpleGrantedAuthority::new)
                .map(authority -> (GrantedAuthority) authority)
                .toList();
    }

    private BusinessAdminAssignment createBusinessAdminAssignment(
            UUID adminUserId,
            Business business,
            java.time.Instant revokedAt
    ) {
        BusinessAdminAssignment assignment = BeanUtils.instantiateClass(
                BusinessAdminAssignment.class
        );
        assignment.setAdminUserId(adminUserId);
        assignment.setBusiness(business);
        assignment.setRevokedAt(revokedAt);
        return assignment;
    }

    private Business createBusiness(UUID ownerId, String name) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setCreatedByUserId(ownerId);
        business.setName(name);
        business.setTimezone("Asia/Colombo");
        business.setPublic(true);
        return business;
    }
}
