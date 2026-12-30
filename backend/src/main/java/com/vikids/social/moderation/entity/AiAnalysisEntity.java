package com.vikids.social.moderation.entity;

import com.vikids.social.moderation.worker.AiModerationClient;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import org.springframework.data.domain.Persistable;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

// Kết quả phân tích AI bất biến (append-only - RULE-A06, advisory-only - RULE-A01):
// không cho phép update/delete, tách biệt ai_label với human_label (RULE-A04)
@Entity
@Immutable
@Table(name = "ai_analyses")
public class AiAnalysisEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "job_id", nullable = false, unique = true)
    private UUID jobId;

    @Column(name = "entity_type", length = 32)
    private String entityType;

    @Column(name = "entity_id")
    private UUID entityId;

    @Column(name = "content_revision")
    private Integer contentRevision;

    @Column(name = "model_version", nullable = false, length = 100)
    private String modelVersion;

    @Column(name = "lexicon_version", length = 64)
    private String lexiconVersion;

    @Column(name = "threshold")
    private Double threshold;

    @Column(name = "toxicity_score", nullable = false)
    private double toxicityScore;

    @Column(name = "ai_label", nullable = false, length = 32)
    private String aiLabel;

    @Column(name = "suggested_action", nullable = false, length = 24)
    private String suggestedAction;

    @Column(name = "decision_authority", nullable = false, length = 16)
    private String decisionAuthority = AiModerationClient.ADVISORY_AUTHORITY;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "source_scores_json", nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> sourceScoresJson = new LinkedHashMap<>();

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "signals_json", nullable = false, columnDefinition = "jsonb")
    private List<String> signalsJson = new ArrayList<>();

    @Column(name = "analyzed_at", nullable = false)
    private OffsetDateTime analyzedAt;

    @Transient
    private boolean isNew = false;

    protected AiAnalysisEntity() {}

    public AiAnalysisEntity(
            UUID id,
            UUID jobId,
            String entityType,
            UUID entityId,
            Integer contentRevision,
            String modelVersion,
            String lexiconVersion,
            Double threshold,
            double toxicityScore,
            String aiLabel,
            String suggestedAction,
            String decisionAuthority,
            Map<String, Object> sourceScoresJson,
            List<String> signalsJson,
            OffsetDateTime analyzedAt
    ) {
        if (!AiModerationClient.ADVISORY_AUTHORITY.equals(decisionAuthority)) {
            throw new IllegalArgumentException("decision_authority bắt buộc phải là 'advisory'");
        }
        if (!Double.isFinite(toxicityScore) || toxicityScore < 0.0 || toxicityScore > 1.0) {
            throw new IllegalArgumentException("toxicity_score phải nằm trong khoảng [0.0, 1.0]");
        }
        this.id = Objects.requireNonNull(id, "id không được null");
        this.jobId = Objects.requireNonNull(jobId, "jobId không được null");
        this.entityType = entityType;
        this.entityId = entityId;
        this.contentRevision = contentRevision;
        this.modelVersion = Objects.requireNonNull(modelVersion, "modelVersion không được null");
        this.lexiconVersion = lexiconVersion;
        this.threshold = threshold;
        this.toxicityScore = toxicityScore;
        this.aiLabel = Objects.requireNonNull(aiLabel, "aiLabel không được null");
        this.suggestedAction = Objects.requireNonNull(suggestedAction, "suggestedAction không được null");
        this.decisionAuthority = decisionAuthority;
        this.sourceScoresJson = sourceScoresJson == null
                ? new LinkedHashMap<>()
                : new LinkedHashMap<>(sourceScoresJson);
        this.signalsJson = signalsJson == null
                ? new ArrayList<>()
                : new ArrayList<>(signalsJson);
        this.analyzedAt = Objects.requireNonNull(analyzedAt, "analyzedAt không được null");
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

    public UUID getJobId() {
        return jobId;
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

    public String getModelVersion() {
        return modelVersion;
    }

    public String getLexiconVersion() {
        return lexiconVersion;
    }

    public Double getThreshold() {
        return threshold;
    }

    public double getToxicityScore() {
        return toxicityScore;
    }

    public String getAiLabel() {
        return aiLabel;
    }

    public String getSuggestedAction() {
        return suggestedAction;
    }

    public String getDecisionAuthority() {
        return decisionAuthority;
    }

    public Map<String, Object> getSourceScoresJson() {
        return Collections.unmodifiableMap(sourceScoresJson);
    }

    public List<String> getSignalsJson() {
        return Collections.unmodifiableList(signalsJson);
    }

    public OffsetDateTime getAnalyzedAt() {
        return analyzedAt;
    }
}
