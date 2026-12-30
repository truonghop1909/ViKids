package com.vikids.social.chat.entity;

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

// Dùng chung cho hội thoại 1-1 (DIRECT) và Nhóm chat (GROUP); giữ entity_type = 'DIRECT_MESSAGE'
// và luôn lưu nguyên văn bản gốc chưa che *** vào CSDL (RULE-S07 / RULE-A06)
@Entity
@Table(name = "direct_messages")
public class DirectMessageEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "conversation_id", nullable = false)
    private UUID conversationId;

    @Column(name = "sender_id", nullable = false)
    private UUID senderId;

    @Column(name = "media_id")
    private UUID mediaId;

    @Column(name = "body", columnDefinition = "TEXT")
    private String body;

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

    @Transient
    private boolean isNew = false;

    protected DirectMessageEntity() {}

    public DirectMessageEntity(
            UUID id,
            UUID conversationId,
            UUID senderId,
            UUID mediaId,
            String body,
            String createKey,
            String requestHash,
            OffsetDateTime createdAt
    ) {
        this.id = id;
        this.conversationId = conversationId;
        this.senderId = senderId;
        this.mediaId = mediaId;
        this.body = body;
        this.contentRevision = 1;
        this.decisionVersion = 1;
        this.visibilityStatus = VisibilityStatus.PUBLISHED.name();
        this.reviewStatus = ReviewStatus.NOT_REQUIRED.name();
        this.riskTier = RiskTier.UNKNOWN.name();
        this.reportCount = 0;
        this.priorityScore = 0.0;
        this.createKey = createKey;
        this.requestHash = requestHash;
        this.createdAt = createdAt;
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

    public UUID getConversationId() {
        return conversationId;
    }

    public UUID getSenderId() {
        return senderId;
    }

    public UUID getMediaId() {
        return mediaId;
    }

    public String getBody() {
        return body;
    }

    public void setBody(String body) {
        this.body = body;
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
}
