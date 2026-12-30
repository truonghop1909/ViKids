package com.vikids.social.chat.entity;

import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(name = "conversation_role_permissions")
public class ConversationRolePermissionEntity {

    @EmbeddedId
    private ConversationRolePermissionId id;

    protected ConversationRolePermissionEntity() {}

    public ConversationRolePermissionEntity(String roleCode, String functionCode, String commandCode) {
        this.id = new ConversationRolePermissionId(roleCode, functionCode, commandCode);
    }

    public ConversationRolePermissionId getId() {
        return id;
    }
}
