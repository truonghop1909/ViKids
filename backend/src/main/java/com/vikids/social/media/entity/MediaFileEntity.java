package com.vikids.social.media.entity;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.common.enums.MediaType;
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
import java.util.UUID;

// Lưu tệp ảnh (IMAGE <= 5MB sau xóa EXIF/GPS và nén) dùng chung cho bài viết và tin nhắn chat (RULE-S05)
@Entity
@Table(name = "media_files")
public class MediaFileEntity implements Persistable<UUID> {

    @Id
    private UUID id;

    @Column(name = "post_id")
    private UUID postId;

    @Column(name = "uploader_id", nullable = false)
    private UUID uploaderId;

    @Column(name = "media_type", nullable = false, length = 16)
    private String mediaType = MediaType.IMAGE.name();

    @Column(name = "storage_path", nullable = false, length = 500)
    private String storagePath;

    @Column(name = "mime_type", nullable = false, length = 64)
    private String mimeType;

    @Column(name = "file_size_bytes", nullable = false)
    private long fileSizeBytes;

    @Column(name = "sha256_checksum", nullable = false, length = 64)
    private String sha256Checksum;

    @Column(name = "ocr_text", columnDefinition = "TEXT")
    private String ocrText;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "ocr_boxes_json", columnDefinition = "jsonb")
    private JsonNode ocrBoxesJson;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "visual_safety_json", columnDefinition = "jsonb")
    private JsonNode visualSafetyJson;

    @Column(name = "created_at", nullable = false)
    private OffsetDateTime createdAt;

    @Transient
    private boolean isNew = false;

    protected MediaFileEntity() {}

    public MediaFileEntity(
            UUID id,
            UUID uploaderId,
            String storagePath,
            String mimeType,
            long fileSizeBytes,
            String sha256Checksum,
            OffsetDateTime createdAt
    ) {
        this.id = id;
        this.uploaderId = uploaderId;
        this.mediaType = MediaType.IMAGE.name();
        this.storagePath = storagePath;
        this.mimeType = mimeType;
        this.fileSizeBytes = fileSizeBytes;
        this.sha256Checksum = sha256Checksum;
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

    public UUID getPostId() {
        return postId;
    }

    public void setPostId(UUID postId) {
        this.postId = postId;
    }

    public UUID getUploaderId() {
        return uploaderId;
    }

    public String getMediaType() {
        return mediaType;
    }

    public String getStoragePath() {
        return storagePath;
    }

    public String getMimeType() {
        return mimeType;
    }

    public long getFileSizeBytes() {
        return fileSizeBytes;
    }

    public String getSha256Checksum() {
        return sha256Checksum;
    }

    public String getOcrText() {
        return ocrText;
    }

    public void setOcrText(String ocrText) {
        this.ocrText = ocrText;
    }

    public JsonNode getOcrBoxesJson() {
        return ocrBoxesJson;
    }

    public void setOcrBoxesJson(JsonNode ocrBoxesJson) {
        this.ocrBoxesJson = ocrBoxesJson;
    }

    public JsonNode getVisualSafetyJson() {
        return visualSafetyJson;
    }

    public void setVisualSafetyJson(JsonNode visualSafetyJson) {
        this.visualSafetyJson = visualSafetyJson;
    }

    public OffsetDateTime getCreatedAt() {
        return createdAt;
    }
}
