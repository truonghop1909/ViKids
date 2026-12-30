package com.vikids.social.post;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "post_likes")
public class PostLikeEntity {

    @EmbeddedId
    private PostLikeId id;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    protected PostLikeEntity() {}

    public PostLikeEntity(UUID postId, UUID userId, OffsetDateTime createdAt) {
        this.id = new PostLikeId(postId, userId);
        this.createdAt = createdAt;
    }

    public PostLikeId getId() {
        return id;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
