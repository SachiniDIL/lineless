package com.lineless.queue_service.service;

import com.lineless.queue_service.entity.Business;
import com.lineless.queue_service.entity.Queue;
import com.lineless.queue_service.exception.*;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.BusinessRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueRepository;
import com.lineless.queue_service.repository.QueueSessionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.BeanUtils;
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
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class QueueServiceTest {

    @Mock
    private QueueRepository queueRepository;

    @Mock
    private BusinessRepository businessRepository;

    @Mock
    private QueueSessionRepository queueSessionRepository;

    @Mock
    private BusinessAdminAssignmentRepository businessAdminAssignmentRepository;

    @Mock
    private QueueAdminAssignmentRepository queueAdminAssignmentRepository;

    private QueueService queueService;

    @BeforeEach
    void setUp() {
        queueService = new QueueService(
                queueRepository,
                businessRepository,
                businessAdminAssignmentRepository,
                queueAdminAssignmentRepository,
                queueSessionRepository,
                new AdministratorAuthorizationService(
                        businessAdminAssignmentRepository,
                        queueAdminAssignmentRepository
                )
        );
    }

    @Test
    void shouldCreateQueueForAssignedBusinessAdminEvenWhenTheyDidNotCreateBusiness() {
        UUID creatorId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(creatorId, businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueRepository.existsByBusinessIdAndName(businessId, "Main Queue"))
                .thenReturn(false);
        when(queueRepository.save(any(Queue.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Queue created = queueService.createQueue(
                businessId,
                adminId,
                authorities("ROLE_BUSINESS_ADMIN"),
                "  Main Queue  ",
                "Queue description",
                "  MQ ",
                50,
                10,
                true
        );

        assertThat(created.getBusiness()).isSameAs(business);
        assertThat(created.getName()).isEqualTo("Main Queue");
        assertThat(created.getTicketPrefix()).isEqualTo("MQ");
        assertThat(created.getMaxCapacity()).isEqualTo(50);
        assertThat(created.getAverageServiceTimeMinutes()).isEqualTo(10);
        assertThat(created.isActive()).isTrue();
        assertThat(business.getCreatedByUserId()).isNotEqualTo(adminId);
    }

    @Test
    void shouldRejectCreateByBusinessCreatorWithoutAssignment() {
        UUID creatorId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(creatorId, businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(creatorId, businessId))
                .thenReturn(false);

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        creatorId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Main Queue",
                        null,
                        null,
                        10,
                        5,
                        true
                ))
                .isInstanceOf(BusinessAccessDeniedException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectCreateWhenBusinessAdminIsAssignedToAnotherBusiness() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID otherBusinessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(false);
        lenient().when(businessAdminAssignmentRepository.existsActiveAssignment(
                adminId,
                otherBusinessId
        )).thenReturn(true);

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        adminId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Main Queue",
                        null,
                        null,
                        10,
                        5,
                        true
                ))
                .isInstanceOf(BusinessAccessDeniedException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectCreateWhenBusinessAdminAssignmentIsRevoked() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(false);

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        adminId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Main Queue",
                        null,
                        null,
                        10,
                        5,
                        true
                ))
                .isInstanceOf(BusinessAccessDeniedException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectCreateByQueueAdminEvenWithActiveAssignment() {
        UUID queueAdminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        lenient().when(businessAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId,
                businessId
        )).thenReturn(true);

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        queueAdminId,
                        authorities("ROLE_QUEUE_ADMIN"),
                        "Main Queue",
                        null,
                        null,
                        10,
                        5,
                        true
                ))
                .isInstanceOf(BusinessAccessDeniedException.class);

        verify(businessAdminAssignmentRepository, never()).existsActiveAssignment(any(), any());
        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectCreateByPlatformAdminEvenIfTheyCreatedTheBusiness() {
        UUID platformAdminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(platformAdminId, businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        lenient().when(businessAdminAssignmentRepository.existsActiveAssignment(
                platformAdminId,
                businessId
        )).thenReturn(true);

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        platformAdminId,
                        authorities("ROLE_ADMIN"),
                        "Main Queue",
                        null,
                        null,
                        10,
                        5,
                        true
                ))
                .isInstanceOf(BusinessAccessDeniedException.class);

        verify(businessAdminAssignmentRepository, never()).existsActiveAssignment(any(), any());
        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectDuplicateQueueNamesOnCreate() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueRepository.existsByBusinessIdAndName(businessId, "Main"))
                .thenReturn(true);

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        adminId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Main",
                        null,
                        null,
                        10,
                        5,
                        true
                ))
                .isInstanceOf(DuplicateQueueNameException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldAllowAssignedBusinessAdminToManageQueuesTheyDidNotCreate() {
        UUID creatorId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(creatorId, businessId);
        Queue queue = createQueue(creatorId, business, "Old Queue");
        queue.setId(queueId);
        queue.setActive(false);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(queue));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueRepository.existsByBusinessIdAndNameAndIdNot(
                businessId,
                "New Queue",
                queueId
        )).thenReturn(false);
        when(queueRepository.save(any(Queue.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(queueSessionRepository.existsByQueueId(queueId))
                .thenReturn(false);

        Queue updated = queueService.updateQueue(
                queueId,
                adminId,
                authorities("ROLE_BUSINESS_ADMIN"),
                "New Queue",
                "Updated",
                "NEW",
                100,
                15,
                false
        );
        assertThat(updated.getName()).isEqualTo("New Queue");
        assertThat(updated.getTicketPrefix()).isEqualTo("NEW");
        assertThat(updated.isActive()).isFalse();

        Queue activated = queueService.activateQueue(
                queueId, adminId, authorities("ROLE_BUSINESS_ADMIN")
        );
        assertThat(activated.isActive()).isTrue();

        Queue deactivated = queueService.deactivateQueue(
                queueId, adminId, authorities("ROLE_BUSINESS_ADMIN")
        );
        assertThat(deactivated.isActive()).isFalse();

        queueService.deleteQueue(queueId, adminId, authorities("ROLE_BUSINESS_ADMIN"));
        verify(queueRepository).delete(queue);
        assertThat(business.getCreatedByUserId()).isNotEqualTo(adminId);
    }

    @Test
    void shouldAllowAssignedQueueAdminToManageTheirAssignedQueue() {
        UUID queueAdminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Assigned Queue");
        queue.setId(queueId);
        queue.setActive(false);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(queue));
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, businessId, queueId
        )).thenReturn(true);
        when(queueRepository.existsByBusinessIdAndNameAndIdNot(
                businessId, "Renamed", queueId
        )).thenReturn(false);
        when(queueRepository.save(any(Queue.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(queueSessionRepository.existsByQueueId(queueId))
                .thenReturn(false);

        Queue updated = queueService.updateQueue(
                queueId,
                queueAdminId,
                authorities("ROLE_QUEUE_ADMIN"),
                "Renamed",
                null,
                null,
                20,
                8,
                true
        );
        assertThat(updated.getName()).isEqualTo("Renamed");

        assertThat(queueService.activateQueue(
                queueId, queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        ).isActive()).isTrue();
        assertThat(queueService.deactivateQueue(
                queueId, queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        ).isActive()).isFalse();

        queueService.deleteQueue(queueId, queueAdminId, authorities("ROLE_QUEUE_ADMIN"));
        verify(queueRepository).delete(queue);
    }

    @Test
    void shouldRejectQueueAdminManagingUnassignedQueue() {
        UUID queueAdminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID assignedQueueId = UUID.randomUUID();
        UUID otherQueueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue otherQueue = createQueue(UUID.randomUUID(), business, "Other Queue");
        otherQueue.setId(otherQueueId);

        when(queueRepository.findByIdForUpdate(otherQueueId))
                .thenReturn(Optional.of(otherQueue));
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, businessId, otherQueueId
        )).thenReturn(false);
        lenient().when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, businessId, assignedQueueId
        )).thenReturn(true);

        assertThatThrownBy(() -> queueService.updateQueue(
                otherQueueId,
                queueAdminId,
                authorities("ROLE_QUEUE_ADMIN"),
                "Changed",
                null,
                null,
                10,
                5,
                true
        )).isInstanceOf(QueueAccessDeniedException.class);

        assertThatThrownBy(() -> queueService.activateQueue(
                otherQueueId, queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectQueueAdminManagingQueueInAnotherBusiness() {
        UUID queueAdminId = UUID.randomUUID();
        UUID assignedBusinessId = UUID.randomUUID();
        UUID otherBusinessId = UUID.randomUUID();
        UUID otherQueueId = UUID.randomUUID();
        Business otherBusiness = createBusiness(UUID.randomUUID(), otherBusinessId);
        Queue otherQueue = createQueue(UUID.randomUUID(), otherBusiness, "Foreign Queue");
        otherQueue.setId(otherQueueId);

        when(queueRepository.findByIdForUpdate(otherQueueId))
                .thenReturn(Optional.of(otherQueue));
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, otherBusinessId, otherQueueId
        )).thenReturn(false);
        lenient().when(queueAdminAssignmentRepository.existsActiveAssignment(
                eq(queueAdminId), eq(assignedBusinessId), any()
        )).thenReturn(true);

        assertThatThrownBy(() -> queueService.deactivateQueue(
                otherQueueId, queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        assertThatThrownBy(() -> queueService.deleteQueue(
                otherQueueId, queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        verify(queueRepository, never()).delete(any());
    }

    @Test
    void shouldRejectManagementWhenBusinessAdminAssignmentIsRevoked() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Queue");
        queue.setId(queueId);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(queue));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(false);

        assertThatThrownBy(() -> queueService.updateQueue(
                queueId,
                adminId,
                authorities("ROLE_BUSINESS_ADMIN"),
                "Changed",
                null,
                null,
                10,
                5,
                true
        )).isInstanceOf(QueueAccessDeniedException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectManagementWhenQueueAdminAssignmentIsRevoked() {
        UUID queueAdminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Queue");
        queue.setId(queueId);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(queue));
        when(queueAdminAssignmentRepository.existsActiveAssignment(
                queueAdminId, businessId, queueId
        )).thenReturn(false);

        assertThatThrownBy(() -> queueService.activateQueue(
                queueId,
                queueAdminId,
                authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        assertThatThrownBy(() -> queueService.deleteQueue(
                queueId, queueAdminId, authorities("ROLE_QUEUE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        verify(queueRepository, never()).save(any());
        verify(queueRepository, never()).delete(any());
    }

    @Test
    void shouldRejectManagementByCreatorWithoutAdministratorAssignment() {
        UUID creatorId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(creatorId, businessId);
        Queue queue = createQueue(creatorId, business, "Queue");
        queue.setId(queueId);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(queue));
        when(businessAdminAssignmentRepository.existsActiveAssignment(creatorId, businessId))
                .thenReturn(false);

        assertThatThrownBy(() -> queueService.updateQueue(
                queueId,
                creatorId,
                authorities("ROLE_BUSINESS_ADMIN"),
                "Changed",
                null,
                null,
                10,
                5,
                true
        )).isInstanceOf(QueueAccessDeniedException.class);

        assertThatThrownBy(() -> queueService.deactivateQueue(
                queueId, creatorId, authorities("ROLE_BUSINESS_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectManagementByPlatformAdmin() {
        UUID platformAdminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(platformAdminId, businessId);
        Queue queue = createQueue(platformAdminId, business, "Queue");
        queue.setId(queueId);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(queue));
        lenient().when(businessAdminAssignmentRepository.existsActiveAssignment(
                platformAdminId, businessId
        )).thenReturn(true);

        assertThatThrownBy(() -> queueService.updateQueue(
                queueId,
                platformAdminId,
                authorities("ROLE_ADMIN"),
                "Changed",
                null,
                null,
                10,
                5,
                true
        )).isInstanceOf(QueueAccessDeniedException.class);

        assertThatThrownBy(() -> queueService.deleteQueue(
                queueId, platformAdminId, authorities("ROLE_ADMIN")
        )).isInstanceOf(QueueAccessDeniedException.class);

        verify(businessAdminAssignmentRepository, never()).existsActiveAssignment(any(), any());
        verify(queueRepository, never()).save(any());
        verify(queueRepository, never()).delete(any());
    }

    @Test
    void shouldRejectDuplicateQueueNames() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue existing = createQueue(UUID.randomUUID(), business, "Main");
        existing.setId(queueId);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(existing));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueRepository.existsByBusinessIdAndNameAndIdNot(
                businessId,
                "Duplicate",
                queueId
        )).thenReturn(true);

        assertThatThrownBy(() ->
                queueService.updateQueue(
                        queueId,
                        adminId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Duplicate",
                        null,
                        null,
                        10,
                        5,
                        true
                ))
                .isInstanceOf(DuplicateQueueNameException.class);

        verify(queueRepository, never()).save(any());
    }

    @Test
    void shouldRejectInvalidCapacityAndServiceTime() {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        ownerId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Queue",
                        null,
                        null,
                        0,
                        10,
                        true
                ))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Maximum capacity");

        assertThatThrownBy(() ->
                queueService.createQueue(
                        businessId,
                        ownerId,
                        authorities("ROLE_BUSINESS_ADMIN"),
                        "Queue",
                        null,
                        null,
                        10,
                        -1,
                        true
                ))
                .isInstanceOf(QueueValidationException.class)
                .hasMessageContaining("Average service time");

        verify(queueRepository, never()).save(any());
        verify(businessRepository, never()).findById(any());
    }

    @Test
    void shouldListQueuesByBusiness() {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(ownerId, businessId);
        Queue active = createQueue(ownerId, business, "Active");

        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(business));
        when(queueRepository.findByBusinessIdAndIsActiveTrue(businessId))
                .thenReturn(List.of(active));
        when(businessAdminAssignmentRepository.existsActiveAssignment(ownerId, businessId))
                .thenReturn(true);

        assertThat(queueService.getActiveQueuesByBusiness(
                businessId, ownerId, authorities("ROLE_BUSINESS_ADMIN")
        ))
                .containsExactly(active);
    }

    @Test
    void shouldListAllActiveQueuesForAssignedBusinessAdminWhoDidNotCreateBusiness() {
        UUID creatorId = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(creatorId, businessId);
        Queue firstQueue = createQueue(creatorId, business, "First");
        Queue secondQueue = createQueue(creatorId, business, "Second");

        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueRepository.findByBusinessIdAndIsActiveTrue(businessId))
                .thenReturn(List.of(firstQueue, secondQueue));

        assertThat(queueService.getActiveQueuesByBusiness(
                businessId, adminId, authorities("ROLE_BUSINESS_ADMIN")
        )).containsExactly(firstQueue, secondQueue);
    }

    @Test
    void shouldDenyBusinessAdminWithoutActiveAssignmentEvenWhenTheyCreatedBusiness() {
        UUID creatorId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(creatorId, businessId);
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(creatorId, businessId))
                .thenReturn(false);

        assertThatThrownBy(() -> queueService.getActiveQueuesByBusiness(
                businessId, creatorId, authorities("ROLE_BUSINESS_ADMIN")
        )).isInstanceOf(BusinessAccessDeniedException.class);
        verify(queueRepository, never()).findByBusinessIdAndIsActiveTrue(any());
    }

    @Test
    void shouldListOnlyActiveAssignedQueuesForQueueAdmin() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue assignedQueue = createQueue(UUID.randomUUID(), business, "Assigned");
        List<UUID> assignedQueueIds = List.of(UUID.randomUUID(), UUID.randomUUID());

        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueAdminAssignmentRepository.findActiveQueueIdsForUserAndBusiness(
                adminId, businessId
        )).thenReturn(assignedQueueIds);
        when(queueRepository.findByBusinessIdAndIdInAndIsActiveTrue(
                businessId, assignedQueueIds
        )).thenReturn(List.of(assignedQueue));

        assertThat(queueService.getActiveQueuesByBusiness(
                businessId, adminId, authorities("ROLE_QUEUE_ADMIN")
        )).containsExactly(assignedQueue);
        verify(queueRepository).findByBusinessIdAndIdInAndIsActiveTrue(
                businessId, assignedQueueIds
        );
        verify(queueRepository, never()).findByBusinessIdAndIsActiveTrue(any());
    }

    @Test
    void shouldReturnEmptyListWhenQueueAdminHasNoActiveQueueAssignments() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(createBusiness(UUID.randomUUID(), businessId)));
        when(queueAdminAssignmentRepository.findActiveQueueIdsForUserAndBusiness(
                adminId, businessId
        )).thenReturn(List.of());

        assertThat(queueService.getActiveQueuesByBusiness(
                businessId, adminId, authorities("ROLE_QUEUE_ADMIN")
        )).isEmpty();
        verify(queueRepository, never()).findByBusinessIdAndIdInAndIsActiveTrue(any(), anyList());
    }

    @Test
    void shouldDenyCreatorAndPlatformAdminWithoutAdministratorRoleAndAssignment() {
        UUID creatorId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        when(businessRepository.findById(businessId))
                .thenReturn(Optional.of(createBusiness(creatorId, businessId)));

        assertThatThrownBy(() -> queueService.getActiveQueuesByBusiness(
                businessId, creatorId, authorities("ROLE_USER")
        )).isInstanceOf(BusinessAccessDeniedException.class);
        assertThatThrownBy(() -> queueService.getActiveQueuesByBusiness(
                businessId, creatorId, authorities("ROLE_ADMIN")
        )).isInstanceOf(BusinessAccessDeniedException.class);
        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldPreferBusinessAdminAssignmentWhenUserHasBothRoles() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue activeQueue = createQueue(adminId, business, "All queues");
        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueRepository.findByBusinessIdAndIsActiveTrue(businessId))
                .thenReturn(List.of(activeQueue));

        assertThat(queueService.getActiveQueuesByBusiness(
                businessId,
                adminId,
                authorities("ROLE_BUSINESS_ADMIN", "ROLE_QUEUE_ADMIN")
        )).containsExactly(activeQueue);
        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldUseQueueAdminPathWhenDualRoleUserHasNoBusinessAdminAssignment() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue assignedQueue = createQueue(adminId, business, "Assigned");
        List<UUID> assignedQueueIds = List.of(UUID.randomUUID());

        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.findActiveQueueIdsForUserAndBusiness(
                adminId, businessId
        )).thenReturn(assignedQueueIds);
        when(queueRepository.findByBusinessIdAndIdInAndIsActiveTrue(
                businessId, assignedQueueIds
        )).thenReturn(List.of(assignedQueue));

        assertThat(queueService.getActiveQueuesByBusiness(
                businessId,
                adminId,
                authorities("ROLE_BUSINESS_ADMIN", "ROLE_QUEUE_ADMIN")
        )).containsExactly(assignedQueue);
    }

    @Test
    void shouldAllowNonOwnerToViewQueuesOfPublicBusinessIncludingInactiveQueues() {
        UUID ownerId = UUID.randomUUID();
        UUID userId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(ownerId, businessId);
        Queue active = createQueue(ownerId, business, "Active");
        Queue inactive = createQueue(ownerId, business, "Inactive");
        inactive.setActive(false);

        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueRepository.findByBusinessId(businessId)).thenReturn(List.of(active, inactive));

        assertThat(queueService.getQueuesVisibleToUser(businessId, userId))
                .containsExactly(active, inactive);
        verify(queueRepository).findByBusinessId(businessId);
    }

    @Test
    void shouldAllowAnonymousUserToViewQueuesOfPublicBusiness() {
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Public Queue");

        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueRepository.findByBusinessId(businessId)).thenReturn(List.of(queue));

        assertThat(queueService.getQueuesVisibleToUser(businessId, null))
                .containsExactly(queue);
    }

    @Test
    void shouldAllowOwnerToViewQueuesOfPublicBusiness() {
        UUID ownerId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(ownerId, businessId);
        Queue queue = createQueue(ownerId, business, "Main");

        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueRepository.findByBusinessId(businessId)).thenReturn(List.of(queue));

        assertThat(queueService.getQueuesVisibleToUser(businessId, ownerId))
                .containsExactly(queue);
    }

    @Test
    void shouldListQueuesWhenBusinessPublicFlagIsFalse() {
        UUID businessId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        business.setPublic(false);
        Queue queue = createQueue(UUID.randomUUID(), business, "Legacy Private Queue");

        when(businessRepository.findById(businessId)).thenReturn(Optional.of(business));
        when(queueRepository.findByBusinessId(businessId)).thenReturn(List.of(queue));

        assertThat(queueService.getQueuesVisibleToUser(businessId, null))
                .containsExactly(queue);
        verify(queueRepository).findByBusinessId(businessId);
    }

    @Test
    void shouldRejectMissingBusinessWhenRetrievingVisibleQueues() {
        UUID businessId = UUID.randomUUID();
        when(businessRepository.findById(businessId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> queueService.getQueuesVisibleToUser(
                businessId,
                UUID.randomUUID()
        )).isInstanceOf(BusinessNotFoundException.class);

        verify(queueRepository, never()).findByBusinessId(businessId);
    }

    @Test
    void shouldRejectDeletionWhenSessionsExist() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Queue");
        queue.setId(queueId);

        when(queueRepository.findByIdForUpdate(queueId))
                .thenReturn(Optional.of(queue));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueSessionRepository.existsByQueueId(queueId))
                .thenReturn(true);

        assertThatThrownBy(() ->
                queueService.deleteQueue(queueId, adminId, authorities("ROLE_BUSINESS_ADMIN")))
                .isInstanceOf(QueueInUseException.class);

        verify(queueRepository, never()).delete(any());
    }

    @Test
    void shouldRejectDeletionWhenQueueAdminAssignmentHistoryReferencesQueue() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Queue");
        queue.setId(queueId);
        when(queueRepository.findByIdForUpdate(queueId)).thenReturn(Optional.of(queue));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueSessionRepository.existsByQueueId(queueId)).thenReturn(false);
        when(queueAdminAssignmentRepository.existsByQueueId(queueId)).thenReturn(true);

        assertThatThrownBy(() -> queueService.deleteQueue(
                queueId, adminId, authorities("ROLE_BUSINESS_ADMIN")))
                .isInstanceOf(QueueInUseException.class);
        verify(queueRepository, never()).delete(any());
    }

    @Test
    void shouldNotTranslateUnrelatedQueueDeleteIntegrityFailures() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Queue");
        queue.setId(queueId);
        when(queueRepository.findByIdForUpdate(queueId)).thenReturn(Optional.of(queue));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueSessionRepository.existsByQueueId(queueId)).thenReturn(false);
        when(queueAdminAssignmentRepository.existsByQueueId(queueId)).thenReturn(false);
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataIntegrityViolationException(
                "unrelated")).when(queueRepository).flush();

        assertThatThrownBy(() -> queueService.deleteQueue(
                queueId, adminId, authorities("ROLE_BUSINESS_ADMIN")))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class);
    }

    @Test
    void shouldTranslateQueueAssignmentForeignKeyViolation() {
        UUID adminId = UUID.randomUUID();
        UUID businessId = UUID.randomUUID();
        UUID queueId = UUID.randomUUID();
        Business business = createBusiness(UUID.randomUUID(), businessId);
        Queue queue = createQueue(UUID.randomUUID(), business, "Queue");
        queue.setId(queueId);
        when(queueRepository.findByIdForUpdate(queueId)).thenReturn(Optional.of(queue));
        when(businessAdminAssignmentRepository.existsActiveAssignment(adminId, businessId))
                .thenReturn(true);
        when(queueSessionRepository.existsByQueueId(queueId)).thenReturn(false);
        when(queueAdminAssignmentRepository.existsByQueueId(queueId)).thenReturn(false);
        String constraint = "fk_queue_admin_assignments_queue_business";
        org.hibernate.exception.ConstraintViolationException violation =
                new org.hibernate.exception.ConstraintViolationException(
                        "assignment reference", new SQLException("foreign key"), constraint);
        org.mockito.Mockito.doThrow(new org.springframework.dao.DataIntegrityViolationException(
                "delete conflict", violation)).when(queueRepository).flush();

        assertThatThrownBy(() -> queueService.deleteQueue(
                queueId, adminId, authorities("ROLE_BUSINESS_ADMIN")))
                .isInstanceOf(QueueInUseException.class);
    }

    private Collection<GrantedAuthority> authorities(String... roles) {
        return java.util.Arrays.stream(roles)
                .map(SimpleGrantedAuthority::new)
                .map(authority -> (GrantedAuthority) authority)
                .toList();
    }

    private Business createBusiness(UUID ownerId, UUID businessId) {
        Business business = BeanUtils.instantiateClass(Business.class);
        business.setId(businessId);
        business.setCreatedByUserId(ownerId);
        business.setName("Business");
        business.setTimezone("Asia/Colombo");
        business.setPublic(true);
        return business;
    }

    private Queue createQueue(UUID ownerId, Business business, String name) {
        Queue queue = BeanUtils.instantiateClass(Queue.class);
        queue.setBusiness(business);
        queue.setName(name);
        queue.setMaxCapacity(50);
        queue.setAverageServiceTimeMinutes(10);
        queue.setActive(true);
        return queue;
    }
}
