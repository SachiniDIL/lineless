package com.lineless.auth_service.repository;

import com.lineless.auth_service.entity.UserRole;
import com.lineless.auth_service.entity.UserRoleAssignment;
import com.lineless.auth_service.entity.UserRoleAssignmentId;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.UUID;

public interface UserRoleAssignmentRepository extends JpaRepository<UserRoleAssignment, UserRoleAssignmentId> {

    @Query("""
            SELECT ura.id.role
            FROM UserRoleAssignment ura
            WHERE ura.id.userId = :userId
            ORDER BY ura.id.role ASC
            """)
    List<UserRole> findRolesByUserId(@Param("userId") UUID userId);
}
