package com.vikids.social.auth.entity;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "permissions")
public class PermissionEntity {

    @EmbeddedId
    private PermissionId id;

    protected PermissionEntity() {}

    public PermissionEntity(String roleCode, String functionCode, String commandCode) {
        this.id = new PermissionId(roleCode, functionCode, commandCode);
    }

    public PermissionId getId() {
        return id;
    }
}
