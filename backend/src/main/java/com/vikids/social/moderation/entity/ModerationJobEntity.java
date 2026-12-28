package com.vikids.social.moderation.entity;

import com.vikids.social.common.enums.ModerationJobStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.springframework.data.domain.Persistable;

import java.time.OffsetDateTime;
import java.util.UUID;

// Hàng đợi kiểm duyệt AI bất đồng bộ bền vững (FOR UPDATE SKIP LOCKED + lease/retry - RULE-D04)
@Entity
@Table(name = "moderation_jobs")
public class ModerationJobEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "request_id", unique = true)
    private UUID requestId;

    @Column(name = "entity_type", nullable = false, length = 32)
    private String entityType;

    @Column(name = "entity_id", nullable = false)
    private UUID entityId;

    @Column(name = "content_revision", nullable = false)
    private int contentRevision;

    @Column(name = "expected_decision_version", nullable = false)
    private int expectedDecisionVersion = 1;

    @Column(name = "policy_version", length = 32)
    private String policyVersion;

    @Column(name = "status", nullable = false, length = 24)
    private String status = ModerationJobStatus.QUEUED.name();

    @Column(name = "outcome", length = 24)
    private String outcome;

    @Column(name = "attempts", nullable = false)
    private int attempts = 0;

    @Column(name = "claim_token")
    private UUID claimToken;

    @Column(name = "lease_until")
    private OffsetDateTime leaseUntil;

    @Column(name = "next_retry_at")
    private OffsetDateTime nextRetryAt;

    @Column(name = "last_error", length = 255)
    private String lastError;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Transient
    private boolean isNew = false;

    protected ModerationJobEntity() {}

    public ModerationJobEntity(
            UUID id,
            UUID requestId,
            String entityType,
            UUID entityId,
            int contentRevision,
            int expectedDecisionVersion,
            String policyVersion,
            OffsetDateTime now
    ) {
        this.id = id;
        this.requestId = requestId;
        this.entityType = entityType;
        this.entityId = entityId;
        this.contentRevision = contentRevision;
        this.expectedDecisionVersion = expectedDecisionVersion;
        this.policyVersion = policyVersion;
        this.status = ModerationJobStatus.QUEUED.name();
        this.attempts = 0;
        this.createdAt = now;
        this.updatedAt = now;
        this.isNew = true;
    }

    @Override
    public UUID getId() {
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

    public UUID getRequestId() {
        return requestId;
    }

    public String getEntityType() {
        return entityType;
    }

    public UUID getEntityId() {
        return entityId;
    }

    public int getContentRevision() {
        return contentRevision;
    }

    public int getExpectedDecisionVersion() {
        return expectedDecisionVersion;
    }

    public String getPolicyVersion() {
        return policyVersion;
    }

    public void setPolicyVersion(String policyVersion) {
        this.policyVersion = policyVersion;
    }

    public String getStatus() {
        return status;
    }

    public void setStatus(String status) {
        this.status = status;
    }

    public String getOutcome() {
        return outcome;
    }

    public void setOutcome(String outcome) {
        this.outcome = outcome;
    }

    public int getAttempts() {
        return attempts;
    }

    public void setAttempts(int attempts) {
        this.attempts = attempts;
    }

    public UUID getClaimToken() {
        return claimToken;
    }

    public void setClaimToken(UUID claimToken) {
        this.claimToken = claimToken;
    }

    public OffsetDateTime getLeaseUntil() {
        return leaseUntil;
    }

    public void setLeaseUntil(OffsetDateTime leaseUntil) {
        this.leaseUntil = leaseUntil;
    }

    public OffsetDateTime getNextRetryAt() {
        return nextRetryAt;
    }

    public void setNextRetryAt(OffsetDateTime nextRetryAt) {
        this.nextRetryAt = nextRetryAt;
    }

    public String getLastError() {
        return lastError;
    }

    public void setLastError(String lastError) {
        this.lastError = lastError;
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
