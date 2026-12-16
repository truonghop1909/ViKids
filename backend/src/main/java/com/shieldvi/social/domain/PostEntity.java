package com.shieldvi.social.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "posts")
public class PostEntity {

    @Id
    private UUID id;

    @Column(name = "author_id", nullable = false)
    private UUID authorId;

    @Column(nullable = false, columnDefinition = "TEXT")
    private String body;

    @Column(name = "content_revision", nullable = false)
    private int contentRevision = 1;

    @Column(name = "visibility_status", nullable = false, length = 24)
    private String visibilityStatus = "PENDING_MODERATION";

    @Column(name = "review_status", nullable = false, length = 24)
    private String reviewStatus = "QUEUED";

    @Column(name = "risk_tier", nullable = false, length = 16)
    private String riskTier = "UNKNOWN";

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    protected PostEntity() {}

    public UUID getId() { return id; }
    public UUID getAuthorId() { return authorId; }
    public String getBody() { return body; }
    public int getContentRevision() { return contentRevision; }
    public String getVisibilityStatus() { return visibilityStatus; }
    public String getReviewStatus() { return reviewStatus; }
    public String getRiskTier() { return riskTier; }
    public OffsetDateTime getCreatedAt() { return createdAt; }
    public OffsetDateTime getUpdatedAt() { return updatedAt; }
}
