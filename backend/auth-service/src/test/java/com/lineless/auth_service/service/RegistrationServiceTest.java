
package com.lineless.auth_service.service;

import com.lineless.auth_service.dto.request.RegisterRequest;
import com.lineless.auth_service.entity.User;
import com.lineless.auth_service.entity.UserRole;
import com.lineless.auth_service.entity.UserRoleAssignment;
import com.lineless.auth_service.repository.UserRepository;
import com.lineless.auth_service.repository.UserRoleAssignmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionOperations;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class RegistrationServiceTest {

    @Mock
    private UserRepository userRepository;

    @Mock
    private UserRoleAssignmentRepository userRoleAssignmentRepository;

    private RegistrationService registrationService;

    @BeforeEach
    void setUp() {
        registrationService = new RegistrationService(
                userRepository,
                userRoleAssignmentRepository,
                new BCryptPasswordEncoder(),
                TransactionOperations.withoutTransaction()
        );
    }

    @Test
    void registersUserSuccessfully() {

        RegisterRequest request = new RegisterRequest(
                "Jane Smith",
                "jane@example.com",
                "password123"
        );

        when(userRepository.existsByEmail("jane@example.com"))
                .thenReturn(false);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        Optional<User> result = registrationService.register(request);

        assertThat(result).isPresent();

        User user = result.orElseThrow();

        assertThat(user.getName()).isEqualTo("Jane Smith");
        assertThat(user.getEmail()).isEqualTo("jane@example.com");

        verify(userRepository).saveAndFlush(any(User.class));
    }

    @Test
    void returnsEmptyWhenEmailAlreadyExists() {

        RegisterRequest request = new RegisterRequest(
                "Jane Smith",
                "jane@example.com",
                "password123"
        );

        when(userRepository.existsByEmail("jane@example.com"))
                .thenReturn(true);

        Optional<User> result = registrationService.register(request);

        assertThat(result).isEmpty();

        verify(userRepository, never()).saveAndFlush(any(User.class));
    }

    @Test
    void hashesPasswordUsingBcrypt() {

        RegisterRequest request = new RegisterRequest(
                "Jane Smith",
                "jane@example.com",
                "password123"
        );

        when(userRepository.existsByEmail("jane@example.com"))
                .thenReturn(false);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        User user = registrationService.register(request).orElseThrow();

        assertThat(user.getPasswordHash())
                .isNotEqualTo(request.password())
                .startsWith("$2");

        assertThat(new BCryptPasswordEncoder()
                .matches(request.password(), user.getPasswordHash()))
                .isTrue();
    }

    @Test
    void assignsUserRoleToNewUsers() {

        RegisterRequest request = new RegisterRequest(
                "Jane Smith",
                "jane@example.com",
                "password123"
        );

        when(userRepository.existsByEmail("jane@example.com"))
                .thenReturn(false);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        User user = registrationService.register(request).orElseThrow();

        ArgumentCaptor<UserRoleAssignment> roleCaptor =
                ArgumentCaptor.forClass(UserRoleAssignment.class);
        verify(userRoleAssignmentRepository).saveAndFlush(roleCaptor.capture());
        assertThat(roleCaptor.getValue().getUser()).isSameAs(user);
        assertThat(roleCaptor.getValue().getRole()).isEqualTo(UserRole.USER);
    }

    @Test
    void shouldNormalizeEmailBeforeSavingUser() {

        RegisterRequest request = new RegisterRequest(
                "Jane Smith",
                "  JANE@EXAMPLE.COM  ",
                "password123"
        );

        when(userRepository.existsByEmail("jane@example.com"))
                .thenReturn(false);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        User user = registrationService.register(request).orElseThrow();

        assertThat(user.getEmail()).isEqualTo("jane@example.com");

        verify(userRepository).existsByEmail("jane@example.com");
    }

    @Test
    void shouldReturnEmptyWhenEmailIsRegisteredConcurrently() {

        RegisterRequest request = new RegisterRequest(
                "Jane Smith",
                "jane@example.com",
                "password123"
        );

        when(userRepository.existsByEmail("jane@example.com"))
                .thenReturn(false, true);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenThrow(new DataIntegrityViolationException(
                        "Duplicate email"
                ));

        Optional<User> result = registrationService.register(request);

        assertThat(result).isEmpty();

        verify(userRepository, times(2))
                .existsByEmail("jane@example.com");

        verify(userRepository).saveAndFlush(any(User.class));
    }

    @Test
    void shouldRethrowWhenDatabaseErrorIsNotCausedByDuplicateEmail() {

        RegisterRequest request = new RegisterRequest(
                "Jane Smith",
                "jane@example.com",
                "password123"
        );

        DataIntegrityViolationException databaseException =
                new DataIntegrityViolationException("Unexpected constraint violation");

        when(userRepository.existsByEmail("jane@example.com"))
                .thenReturn(false, false);

        when(userRepository.saveAndFlush(any(User.class)))
                .thenThrow(databaseException);

        assertThatThrownBy(() -> registrationService.register(request))
                .isSameAs(databaseException);

        verify(userRepository, times(2))
                .existsByEmail("jane@example.com");
    }
}
