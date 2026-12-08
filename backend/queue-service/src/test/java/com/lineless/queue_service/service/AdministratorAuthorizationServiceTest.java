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
    void shouldAllowUserWithActiveBusinessAdminAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID
        ));
        verify(businessAdminAssignmentRepository).existsActiveAssignment(USER_ID, BUSINESS_ID);
    }

    @Test
    void shouldAllowAdminWithActiveBusinessAdminAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_ADMIN"), BUSINESS_ID
        ));
    }

    @Test
    void shouldDenyUserWithoutBusinessAdminAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldDenyAdminWithoutBusinessAdminAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireBusinessAdmin(
                USER_ID, authorities("ROLE_ADMIN"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldDenyRevokedBusinessAdminAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireBusinessManagement(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldDenyBusinessAdminAssignmentForAnotherBusiness() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, OTHER_BUSINESS_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireBusinessManagement(
                USER_ID, authorities("ROLE_USER"), OTHER_BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);
        verify(businessAdminAssignmentRepository)
                .existsActiveAssignment(USER_ID, OTHER_BUSINESS_ID);
    }

    @Test
    void shouldAllowUserWithActiveParentAndChildAssignmentsForAssignedQueue() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID, QUEUE_ID
        ));
    }

    @Test
    void shouldAllowAdminWithActiveParentAndChildAssignmentsForAssignedQueue() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_ADMIN"), BUSINESS_ID, QUEUE_ID
        ));
    }

    @Test
    void shouldDenyQueueAdminWhenParentAssignmentIsMissingOrRevoked() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
    }

    @Test
    void shouldDenyQueueAdminWhenChildAssignmentIsMissingOrRevoked() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_ADMIN"), BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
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
    void shouldRequireBusinessAdminRoleForRoleBasedCallers() {
        assertDoesNotThrow(() ->
                authorizationService.requireBusinessAdminRole(authorities("ROLE_BUSINESS_ADMIN")));
        assertThatThrownBy(() ->
                authorizationService.requireBusinessAdminRole(authorities("ROLE_USER")))
                .isInstanceOf(BusinessAccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireBusinessAdminRole(null))
                .isInstanceOf(BusinessAccessDeniedException.class);
    }

    @Test
    void shouldDenyQueueAdminForUnassignedQueueOrBusiness() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, OTHER_BUSINESS_ID))
                .thenReturn(false);
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, OTHER_BUSINESS_ID, QUEUE_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, OTHER_QUEUE_ID))
                .thenReturn(false);

        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_USER"), OTHER_BUSINESS_ID, QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
        assertThatThrownBy(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID, OTHER_QUEUE_ID
        )).isInstanceOf(QueueAccessDeniedException.class);
    }

    @Test
    void shouldNotAllowQueueAdminToManageWholeBusiness() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        assertThatThrownBy(() -> authorizationService.requireBusinessManagement(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID
        )).isInstanceOf(BusinessAccessDeniedException.class);

        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldAllowBusinessAdminToManageQueueWithoutQueueAssignment() {
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, authorities("ROLE_USER"), BUSINESS_ID, QUEUE_ID
        ));

        verifyNoInteractions(queueAdminAssignmentRepository);
    }

    @Test
    void shouldAllowEitherApplicableAssignmentWhenUserHasBothCapabilities() {
        Collection<GrantedAuthority> accountRole = authorities("ROLE_USER");
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(true);

        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, accountRole, BUSINESS_ID, QUEUE_ID
        ));

        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(true);
        assertDoesNotThrow(() -> authorizationService.requireQueueManagement(
                USER_ID, accountRole, BUSINESS_ID, OTHER_QUEUE_ID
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
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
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
        when(businessAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID))
                .thenReturn(false);
        when(queueAdminAssignmentRepository.existsActiveAssignment(USER_ID, BUSINESS_ID, QUEUE_ID))
                .thenReturn(false);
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
