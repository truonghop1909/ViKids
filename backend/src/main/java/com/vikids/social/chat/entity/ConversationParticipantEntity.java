package com.vikids.social.chat.entity;

import com.vikids.social.common.enums.ConversationRoleCode;
import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "conversation_participants")
public class ConversationParticipantEntity implements Persistable<ConversationParticipantId> {

    @EmbeddedId
    private ConversationParticipantId id;

    @Column(name = "role_code", nullable = false, length = 16)
    private String roleCode = ConversationRoleCode.MEMBER.name();

    @Column(name = "last_read_at")
    private OffsetDateTime lastReadAt;

    @Column(name = "joined_at", nullable = false)
    private OffsetDateTime joinedAt;

    @Transient
    private boolean isNew = false;

    protected ConversationParticipantEntity() {}

    public ConversationParticipantEntity(
            UUID conversationId,
            UUID userId,
            String roleCode,
            OffsetDateTime lastReadAt,
            OffsetDateTime joinedAt
    ) {
        this.id = new ConversationParticipantId(conversationId, userId);
        this.roleCode = roleCode;
        this.lastReadAt = lastReadAt;
        this.joinedAt = joinedAt;
        this.isNew = true;
    }

    @Override
    public ConversationParticipantId getId() {
        return id;
    }

    @Override
    public boolean isNew() {
        return isNew;
    }

    @PostLoad
    @PostPersist
    void markNotNew() {
        this.isNew = false;
    }

    public String getRoleCode() {
        return roleCode;
    }

    public void setRoleCode(String roleCode) {
        this.roleCode = roleCode;
    }

    public OffsetDateTime getLastReadAt() {
        return lastReadAt;
    }

    public void setLastReadAt(OffsetDateTime lastReadAt) {
        this.lastReadAt = lastReadAt;
    }

    public OffsetDateTime getJoinedAt() {
        return joinedAt;
    }
}
