package com.vikids.social.comment.entity;

import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.VisibilityStatus;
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

// 100% Publish-First (RULE-A02): bình luận tạo mới lưu ngay visibility_status = PUBLISHED, review_status = NOT_REQUIRED
@Entity
@Table(name = "comments")
public class CommentEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "post_id", nullable = false)
    private UUID postId;

    @Column(name = "parent_id")
    private UUID parentId;

    @Column(name = "author_id", nullable = false)
    private UUID authorId;

    @Column(name = "body", nullable = false, columnDefinition = "TEXT")
    private String body;

    @Column(name = "depth", nullable = false)
    private int depth = 0;

    @Column(name = "content_revision", nullable = false)
    private int contentRevision = 1;

    @Column(name = "decision_version", nullable = false)
    private int decisionVersion = 1;

    @Column(name = "visibility_status", nullable = false, length = 24)
    private String visibilityStatus = VisibilityStatus.PUBLISHED.name();

    @Column(name = "review_status", nullable = false, length = 24)
    private String reviewStatus = ReviewStatus.NOT_REQUIRED.name();

    @Column(name = "risk_tier", nullable = false, length = 16)
    private String riskTier = RiskTier.UNKNOWN.name();

    @Column(name = "policy_version", length = 32)
    private String policyVersion;

    @Column(name = "report_count", nullable = false)
    private int reportCount = 0;

    @Column(name = "priority_score", nullable = false)
    private double priorityScore = 0.0;

    @Column(name = "create_key", length = 64)
    private String createKey;

    @Column(name = "request_hash", length = 64)
    private String requestHash;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private OffsetDateTime updatedAt;

    @Transient
    private boolean isNew = false;

    protected CommentEntity() {}

    public CommentEntity(
            UUID id,
            UUID postId,
            UUID parentId,
            UUID authorId,
            String body,
            int depth,
            String createKey,
            String requestHash,
            OffsetDateTime now
    ) {
        this.id = id;
        this.postId = postId;
        this.parentId = parentId;
        this.authorId = authorId;
        this.body = body;
        this.depth = depth;
        this.contentRevision = 1;
        this.decisionVersion = 1;
        this.visibilityStatus = VisibilityStatus.PUBLISHED.name();
        this.reviewStatus = ReviewStatus.NOT_REQUIRED.name();
        this.riskTier = RiskTier.UNKNOWN.name();
        this.reportCount = 0;
        this.priorityScore = 0.0;
        this.createKey = createKey;
        this.requestHash = requestHash;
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

    public UUID getPostId() {
        return postId;
    }

    public UUID getParentId() {
        return parentId;
    }

    public UUID getAuthorId() {
        return authorId;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
    }

    public int getDepth() {
        return depth;
    }

    public int getContentRevision() {
        return contentRevision;
    }

    public void setContentRevision(int contentRevision) {
        this.contentRevision = contentRevision;
    }

    public int getDecisionVersion() {
        return decisionVersion;
    }

    public void setDecisionVersion(int decisionVersion) {
        this.decisionVersion = decisionVersion;
    }

    public String getVisibilityStatus() {
        return visibilityStatus;
    }

    public void setVisibilityStatus(String visibilityStatus) {
        this.visibilityStatus = visibilityStatus;
    }

    public String getReviewStatus() {
        return reviewStatus;
    }

    public void setReviewStatus(String reviewStatus) {
        this.reviewStatus = reviewStatus;
    }

    public String getRiskTier() {
        return riskTier;
    }

    public void setRiskTier(String riskTier) {
        this.riskTier = riskTier;
    }

    public String getPolicyVersion() {
        return policyVersion;
    }

    public void setPolicyVersion(String policyVersion) {
        this.policyVersion = policyVersion;
    }

    public int getReportCount() {
        return reportCount;
    }

    public void setReportCount(int reportCount) {
        this.reportCount = reportCount;
    }

    public double getPriorityScore() {
        return priorityScore;
    }

    public void setPriorityScore(double priorityScore) {
        this.priorityScore = priorityScore;
    }

    public String getCreateKey() {
        return createKey;
    }

    public String getRequestHash() {
        return requestHash;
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
