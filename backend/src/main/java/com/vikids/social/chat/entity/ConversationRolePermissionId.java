package com.vikids.social.chat.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;

import java.io.Serializable;
import java.util.Objects;

@Embeddable
public class ConversationRolePermissionId implements Serializable {

    @Column(name = "role_code", nullable = false, length = 16)
    private String roleCode;

    @Column(name = "function_code", nullable = false, length = 64)
    private String functionCode;

    @Column(name = "command_code", nullable = false, length = 32)
    private String commandCode;

    protected ConversationRolePermissionId() {}

    public ConversationRolePermissionId(String roleCode, String functionCode, String commandCode) {
        this.roleCode = roleCode;
        this.functionCode = functionCode;
        this.commandCode = commandCode;
    }

    public String getRoleCode() {
        return roleCode;
    }

    public String getFunctionCode() {
        return functionCode;
    }

    public String getCommandCode() {
        return commandCode;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ConversationRolePermissionId that)) return false;
        return Objects.equals(roleCode, that.roleCode)
                && Objects.equals(functionCode, that.functionCode)
                && Objects.equals(commandCode, that.commandCode);
    }

    @Override
    public int hashCode() {
        return Objects.hash(roleCode, functionCode, commandCode);
    }
}
