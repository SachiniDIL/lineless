package com.lineless.auth_service.service;

import com.lineless.auth_service.entity.*;
import com.lineless.auth_service.exception.*;
import com.lineless.auth_service.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import java.util.Optional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserRoleManagementServiceTest {
    UserRepository users;
    UserRoleAssignmentRepository roles;
    UserRoleManagementService service;
    User target;

    @BeforeEach void setup() {
        users=mock(UserRepository.class); roles=mock(UserRoleAssignmentRepository.class);
        service=new UserRoleManagementService(users, roles);
        target=new User(); target.setId(UUID.randomUUID());
        when(users.findById(target.getId())).thenReturn(Optional.of(target));
    }
    @Test void grantsEveryPrivilegedRoleAndTreatsDuplicateAsNoop() {
        for (UserRole role : new UserRole[]{UserRole.ADMIN,UserRole.BUSINESS_ADMIN,UserRole.QUEUE_ADMIN}) {
            when(roles.existsById(new UserRoleAssignmentId(target.getId(),role))).thenReturn(false,true);
            assertTrue(service.grant(target.getId(),role,target));
            assertFalse(service.grant(target.getId(),role,target));
        }
        verify(roles,times(3)).save(any(UserRoleAssignment.class));
    }
    @Test void revokesPrivilegedRolesAndIgnoresUnassigned() {
        for (UserRole role : new UserRole[]{UserRole.ADMIN,UserRole.BUSINESS_ADMIN,UserRole.QUEUE_ADMIN}) {
            when(users.existsById(target.getId())).thenReturn(true);
            when(roles.existsById(new UserRoleAssignmentId(target.getId(),role))).thenReturn(true,false);
            assertTrue(service.revoke(target.getId(),role));
            assertFalse(service.revoke(target.getId(),role));
        }
        verify(roles,times(3)).deleteById(any());
    }
    @Test void rejectsUserRoleAndUnknownTarget() {
        assertThrows(InvalidManagedRoleException.class,()->service.grant(target.getId(),UserRole.USER,target));
        assertThrows(InvalidManagedRoleException.class,()->service.revoke(target.getId(),UserRole.USER));
        UUID absent=UUID.randomUUID(); when(users.findById(absent)).thenReturn(Optional.empty());
        assertThrows(UserNotFoundException.class,()->service.grant(absent,UserRole.ADMIN,target));
        when(users.existsById(absent)).thenReturn(false);
        assertThrows(UserNotFoundException.class,()->service.revoke(absent,UserRole.ADMIN));
    }
}
