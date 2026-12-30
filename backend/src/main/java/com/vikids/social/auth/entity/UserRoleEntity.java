package com.vikids.social.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "user_roles")
public class UserRoleEntity {

    @EmbeddedId
    private UserRoleId id;

    @Column(name = "assigned_by")
    private UUID assignedBy;

    @Column(name = "assigned_at", nullable = false)
    private OffsetDateTime assignedAt;

    protected UserRoleEntity() {}

    public UserRoleEntity(UUID userId, String roleCode, UUID assignedBy, OffsetDateTime assignedAt) {
        this.id = new UserRoleId(userId, roleCode);
        this.assignedBy = assignedBy;
        this.assignedAt = assignedAt;
    }

    public UserRoleId getId() {
        return id;
    }

    public UUID getAssignedBy() {
        return assignedBy;
    }

    public OffsetDateTime getAssignedAt() {
        return assignedAt;
    }
}
