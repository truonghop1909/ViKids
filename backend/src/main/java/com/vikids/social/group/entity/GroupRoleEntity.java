package com.vikids.social.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;

@Entity
@Table(name = "group_roles")
public class GroupRoleEntity {

    @Id
    @Column(name = "code", nullable = false, length = 16)
    private String code;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected GroupRoleEntity() {}

    public GroupRoleEntity(String code, String description, OffsetDateTime createdAt) {
        this.code = code;
        this.description = description;
        this.createdAt = createdAt;
    }

    public String getCode() {
        return code;
    }

    public String getDescription() {
        return description;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
