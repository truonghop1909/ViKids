package com.vikids.social.moderation.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "moderation_claims")
public class ModerationClaimEntity {

    @EmbeddedId
    private ModerationClaimId id;

    @Column(name = "content_revision", nullable = false)
    private int contentRevision;

    @Column(name = "reviewer_id", nullable = false)
    private UUID reviewerId;

    @Column(name = "previous_review_status", nullable = false, length = 32)
    private String previousReviewStatus;

    @Column(name = "lease_until", nullable = false)
    private OffsetDateTime leaseUntil;

    protected ModerationClaimEntity() {}

    public ModerationClaimEntity(
            String entityType,
            UUID entityId,
            int contentRevision,
            UUID reviewerId,
            String previousReviewStatus,
            OffsetDateTime leaseUntil
    ) {
        this.id = new ModerationClaimId(entityType, entityId);
        this.contentRevision = contentRevision;
        this.reviewerId = reviewerId;
        this.previousReviewStatus = previousReviewStatus;
        this.leaseUntil = leaseUntil;
    }

    public ModerationClaimId getId() {
        return id;
    }

    public int getContentRevision() {
        return contentRevision;
    }

    public UUID getReviewerId() {
        return reviewerId;
    }

    public String getPreviousReviewStatus() {
        return previousReviewStatus;
    }

    public OffsetDateTime getLeaseUntil() {
        return leaseUntil;
    }

    public void setLeaseUntil(OffsetDateTime leaseUntil) {
        this.leaseUntil = leaseUntil;
    }
}
