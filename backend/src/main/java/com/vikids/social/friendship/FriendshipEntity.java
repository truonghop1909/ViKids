package com.vikids.social.friendship;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.OffsetDateTime;
import java.util.Objects;
import java.util.UUID;

@Entity
@Table(name = "friendships")
public class FriendshipEntity implements Persistable<FriendshipId> {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_ACCEPTED = "ACCEPTED";
    public static final String STATUS_BLOCKED = "BLOCKED";

    @EmbeddedId
    private FriendshipId id;

    @Column(name = "requester_id", nullable = false)
    private UUID requesterId;

    @Column(name = "status", nullable = false, length = 16)
    private String status;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    // Cài Persistable giúp Spring Data JPA INSERT trực tiếp không cần SELECT kiểm tra trước cho @EmbeddedId
    @Transient
    private boolean isNew = false;

    protected FriendshipEntity() {}

    public FriendshipEntity(
            FriendshipId id,
            UUID requesterId,
            String status,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {
        if (id == null) {
            throw new IllegalArgumentException("FriendshipId không được null");
        }
        if (!Objects.equals(requesterId, id.getUserLowId())
                && !Objects.equals(requesterId, id.getUserHighId())) {
            throw new IllegalArgumentException("requesterId phải trùng user_low_id hoặc user_high_id");
        }
        this.id = id;
        this.requesterId = requesterId;
        this.status = status;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.isNew = true;
    }

    @Override
    public FriendshipId getId() {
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

    public UUID getRequesterId() {
        return requesterId;
    }

    public void setRequesterId(UUID requesterId) {
        this.requesterId = requesterId;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }

    public OffsetDateTime getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(OffsetDateTime updatedAt) {
        this.updatedAt = updatedAt;
    }
}
