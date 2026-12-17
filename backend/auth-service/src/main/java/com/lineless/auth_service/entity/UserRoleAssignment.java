package com.lineless.auth_service.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.CreationTimestamp;

import java.time.OffsetDateTime;

@Entity
@Table(name = "user_roles")
@Getter
@Setter
@NoArgsConstructor
public class UserRoleAssignment {

    @EmbeddedId
    private UserRoleAssignmentId id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId("userId")
    @JoinColumn(name = "user_id", nullable = false)
    private User user;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "granted_by_user_id")
    private User grantedBy;

    @CreationTimestamp
    @Column(name = "created_at", nullable = false, updatable = false)
    private OffsetDateTime createdAt;

    public UserRoleAssignment(User user, UserRole role) {
        this(user, role, null);
    }

    public UserRoleAssignment(User user, UserRole role, User grantedBy) {
        this.id = new UserRoleAssignmentId(user != null ? user.getId() : null, role);
        this.user = user;
        this.grantedBy = grantedBy;
    }

    public UserRole getRole() {
        return id != null ? id.getRole() : null;
    }
}
