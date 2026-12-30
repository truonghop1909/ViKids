package com.vikids.social.chat.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;

@Entity
@Table(name = "conversation_roles")
public class ConversationRoleEntity {

    @Id
    @Column(name = "code", nullable = false, length = 16)
    private String code;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected ConversationRoleEntity() {}

    public ConversationRoleEntity(String code, String description, OffsetDateTime createdAt) {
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
