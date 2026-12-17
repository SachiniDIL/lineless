package com.lineless.auth_service.service;

import com.lineless.auth_service.entity.*;
import com.lineless.auth_service.exception.InvalidManagedRoleException;
import com.lineless.auth_service.exception.UserNotFoundException;
import com.lineless.auth_service.repository.UserRepository;
import com.lineless.auth_service.repository.UserRoleAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserRoleManagementService {
    private final UserRepository userRepository;
    private final UserRoleAssignmentRepository assignments;

    @Transactional
    public boolean grant(UUID userId, UserRole role, User grantedBy) {
        validate(role);
        User target = userRepository.findById(userId).orElseThrow(() -> new UserNotFoundException(userId));
        UserRoleAssignmentId id = new UserRoleAssignmentId(userId, role);
        if (assignments.existsById(id)) return false;
        assignments.save(new UserRoleAssignment(target, role, grantedBy));
        return true;
    }

    @Transactional
    public boolean revoke(UUID userId, UserRole role) {
        validate(role);
        if (!userRepository.existsById(userId)) throw new UserNotFoundException(userId);
        UserRoleAssignmentId id = new UserRoleAssignmentId(userId, role);
        if (!assignments.existsById(id)) return false;
        assignments.deleteById(id);
        return true;
    }

    private void validate(UserRole role) {
        if (role == null || role == UserRole.USER) throw new InvalidManagedRoleException();
    }
}
