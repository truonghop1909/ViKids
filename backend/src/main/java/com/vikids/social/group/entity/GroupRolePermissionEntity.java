package com.vikids.social.group.entity;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "group_role_permissions")
public class GroupRolePermissionEntity {

    @EmbeddedId
    private GroupRolePermissionId id;

    protected GroupRolePermissionEntity() {}

    public GroupRolePermissionEntity(String roleCode, String functionCode, String commandCode) {
        this.id = new GroupRolePermissionId(roleCode, functionCode, commandCode);
    }

    public GroupRolePermissionId getId() {
        return id;
    }
}
