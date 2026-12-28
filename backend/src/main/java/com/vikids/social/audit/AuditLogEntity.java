package com.vikids.social.audit;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import java.time.OffsetDateTime;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// Nhật ký kiểm toán bất biến (append-only - RULE-A06): không update/delete, ghi mọi thay đổi visibility_status
@Entity
@Table(name = "audit_logs")
public class AuditLogEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "entity_type", nullable = false, length = 32)
    private String entityType;

    @Column(name = "entity_id", nullable = false)
    private UUID entityId;

    @Column(name = "content_revision")
    private Integer contentRevision;

    @Column(name = "decision_version")
    private Integer decisionVersion;

    @Column(name = "actor_id")
    private UUID actorId;

    @Column(name = "actor_role", nullable = false, length = 16)
    private String actorRole;

    @Column(name = "event_type", nullable = false, length = 32)
    private String eventType;

    @Column(name = "reason", nullable = false, length = 1000)
    private String reason;

    @Column(name = "before_visibility", length = 24)
    private String beforeVisibility;

    @Column(name = "after_visibility", length = 24)
    private String afterVisibility;

    @Column(name = "policy_version", length = 32)
    private String policyVersion;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "details_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> detailsJson = new LinkedHashMap<>();

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Transient
    private boolean isNew = false;

    protected AuditLogEntity() {}

    public AuditLogEntity(
            UUID id,
            String entityType,
            UUID entityId,
            Integer contentRevision,
            Integer decisionVersion,
            UUID actorId,
            String actorRole,
            String eventType,
            String reason,
            String beforeVisibility,
            String afterVisibility,
            String policyVersion,
            Map<String, Object> detailsJson,
            OffsetDateTime createdAt
    ) {
        this.id = id;
        this.entityType = entityType;
        this.entityId = entityId;
        this.contentRevision = contentRevision;
        this.decisionVersion = decisionVersion;
        this.actorId = actorId;
        this.actorRole = actorRole;
        this.eventType = eventType;
        this.reason = reason;
        this.beforeVisibility = beforeVisibility;
        this.afterVisibility = afterVisibility;
        this.policyVersion = policyVersion;
        this.detailsJson = detailsJson == null ? new LinkedHashMap<>() : new LinkedHashMap<>(detailsJson);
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

    public String getEntityType() {
        return entityType;
    }

    public UUID getEntityId() {
        return entityId;
    }

    public Integer getContentRevision() {
        return contentRevision;
    }

    public Integer getDecisionVersion() {
        return decisionVersion;
    }

    public UUID getActorId() {
        return actorId;
    }

    public String getActorRole() {
        return actorRole;
    }

    public String getEventType() {
        return eventType;
    }

    public String getReason() {
        return reason;
    }

    public String getBeforeVisibility() {
        return beforeVisibility;
    }

    public String getAfterVisibility() {
        return afterVisibility;
    }

    public String getPolicyVersion() {
        return policyVersion;
    }

    public Map<String, Object> getDetailsJson() {
        return Collections.unmodifiableMap(detailsJson);
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
