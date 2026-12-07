package com.lineless.queue_service.service;

import com.lineless.queue_service.exception.BusinessAccessDeniedException;
import com.lineless.queue_service.exception.QueueAccessDeniedException;
import com.lineless.queue_service.exception.QueueValidationException;
import com.lineless.queue_service.repository.BusinessAdminAssignmentRepository;
import com.lineless.queue_service.repository.QueueAdminAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AdministratorAuthorizationServiceTest {

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID BUSINESS_ID = UUID.randomUUID();
    private static final UUID OTHER_BUSINESS_ID = UUID.randomUUID();
    private static final UUID QUEUE_ID = UUID.randomUUID();
    private static final UUID OTHER_QUEUE_ID = UUID.randomUUID();

    @Mock
    private BusinessAdminAssignmentRepository businessAdminAssignmentRepository;

    @Mock
    private QueueAdminAssignmentRepository queueAdminAssignmentRepository;

    private AdministratorAuthorizationService authorizationService;

    @BeforeEach
    void setUp() {
        authorizationService = new AdministratorAuthorizationService(
                businessAdminAssignmentRepository,
                queueAdminAssignmentRepository
        );
    }

    @Test
    void shouldAllowBusinessAdminWithActiveAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_BUSINESS_ADMIN"), BUSINESS_ID
        ));
    }

    @Test
    void shouldDenyBusinessAdminWithoutActiveAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_BUSINESS_ADMIN"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldDenyBusinessAdminRoleMissingEvenWhenAssignmentIsActive() {
        lenient().when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);

        assertThatThrownBy(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);

        verifyNoInteractions(businessAdminAssignmentRepository);
    }

    @Test
    void shouldDenyRevokedBusinessAdminAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireBusinessManagement(
                USER_ID, authorities("ROLE_BUSINESS_ADMIN"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldAllowQueueAdminToManageAssignedQueueWithActiveParentAndChildAssignments() {
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_QUEUE_ADMIN"), BUSINESS_ID, QUEUE_ID
        ));
    }

    @Test
    void shouldDenyQueueAdminWhenParentAssignmentIsRevoked() {
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_QUEUE_ADMIN"), BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
    }

    @Test
    void shouldDenyQueueAdminWhenChildAssignmentIsRevoked() {
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_QUEUE_ADMIN"), BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
    }

    @Test
    void shouldDenyQueueAdminRoleMissingEvenWhenAssignmentIsActive() {
        lenient().when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(true);

        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);

        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldRequireQueueAdminRole() {
        assertDoesNotThrow(() ->
                authorizationService.requireQueueAdminRole(authorities("ROLE_QUEUE_ADMIN")));
        assertThatThrownBy(() ->
                authorizationService.requireQueueAdminRole(authorities("ROLE_BUSINESS_ADMIN")))
                .isInstanceOf(BusinessAccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireQueueAdminRole(null))
                .isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldDenyQueueAdminForUnassignedQueueOrBusiness() {
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, OTHER_BUSINESS_ID, QUEUE_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, OTHER_QUEUE_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_QUEUE_ADMIN"), OTHER_BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_QUEUE_ADMIN"), BUSINESS_ID, OTHER_QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
    }

    @Test
    void shouldNotAllowQueueAdminToManageWholeBusiness() {
        assertThatThrownBy(() -> authorizationService.requireBusinessManagement(
                USER_ID, authorities("ROLE_QUEUE_ADMIN"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);

        verifyNoInteractions(businessAdminAssignmentRepository, queueAdminAssignmentRepository);
    }

    @Test
    void shouldAllowBusinessAdminToManageQueueWithoutQueueAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_BUSINESS_ADMIN"), BUSINESS_ID, QUEUE_ID
        ));

        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldAllowEitherApplicableAssignmentWhenUserHasBothRoles() {
        Collection<GrantedAuthority> roles = authorities("ROLE_BUSINESS_ADMIN", "ROLE_QUEUE_ADMIN");
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, roles, BUSINESS_ID, QUEUE_ID
        ));

        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);
        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, roles, BUSINESS_ID, OTHER_QUEUE_ID
        ));
    }

    @Test
    void shouldAllowPlatformAdminAndDenyPlatformAdminOrdinaryManagement() {
        assertDoesNotThrow(() -> authorizationService.requirePlatformAdmin(
                authorities("ROLE_ADMIN")
        ));

        assertThatThrownBy(() -> authorizationService.requireBusinessManagement(
                USER_ID, authorities("ROLE_ADMIN"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_ADMIN"), BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
    }

    @Test
    void shouldDenyUserOrMissingAuthorities() {
        assertThatThrownBy(() -> authorizationService.requirePlatformAdmin(
                authorities("ROLE_USER")
        )).isInstanceOf(QueueValidationException.class);
        assertThatThrownBy(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, List.of(), BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireBusinessManagement(
                USER_ID, null, BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    private Collection<GrantedAuthority> authorities(String... roles) {
        return java.util.Arrays.stream(roles)
                .map(SimpleGrantedAuthority::new)
                .map(authority -> (GrantedAuthority) authority)
                .toList();
    }
}
