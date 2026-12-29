package com.vikids.social.comment.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "comment_likes")
public class CommentLikeEntity {

    @EmbeddedId
    private CommentLikeId id;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected CommentLikeEntity() {}

    public CommentLikeEntity(UUID commentId, UUID userId, OffsetDateTime createdAt) {
        this.id = new CommentLikeId(commentId, userId);
        this.createdAt = createdAt;
    }

    public CommentLikeId getId() {
        return id;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
