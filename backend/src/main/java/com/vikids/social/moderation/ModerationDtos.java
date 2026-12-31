package com.vikids.social.moderation;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class ModerationDtos {

    private ModerationDtos() {}

    public record PreviewRequest(
            @NotBlank(message = "Nội dung không được để trống")
            @Size(max = 8000, message = "Nội dung tối đa 8000 ký tự")
            String text,
            @Size(max = 8000)
            String parentText
    ) {}

    public record AiModerationRequest(
            @JsonProperty("request_id") String requestId,
            @JsonProperty("content_id") String contentId,
            String text,
            @JsonProperty("parent_text") String parentText,
            @JsonProperty("author_id") String authorId
    ) {}

    public record AiModerationResponse(
            @JsonProperty("schema_version") String schemaVersion,
            @JsonProperty("request_id") String requestId,
            @JsonProperty("content_id") String contentId,
            @JsonProperty("model_version") String modelVersion,
            double threshold,
            @JsonProperty("toxicity_score") double toxicityScore,
            @JsonProperty("ai_label") String aiLabel,
            @JsonProperty("suggested_action") String suggestedAction,
            @JsonProperty("decision_authority") String decisionAuthority,
            List<String> signals,
            String note,
            @JsonProperty("analyzed_at") String analyzedAt
    ) {}

    // =========================================================================
    // Bộ DTO nội bộ snake_case gửi sang Python AI Service (docs/04 Mục 9.2–9.3)
    // =========================================================================

    public static final String AI_SCHEMA_VERSION = "1.0";

    public record AiContextCommentDto(
            @JsonProperty("comment_id") String commentId,
            @JsonProperty("author_id") String authorId,
            @JsonProperty("parent_id") String parentId,
            String text,
            String timestamp
    ) {}

    public record AiContextMessageDto(
            @JsonProperty("message_id") String messageId,
            @JsonProperty("sender_id") String senderId,
            String text,
            @JsonProperty("has_media") boolean hasMedia,
            String timestamp
    ) {}

    public record AiMediaItemDto(
            @JsonProperty("media_id") String mediaId,
            @JsonProperty("media_type") String mediaType,
            @JsonProperty("sha256_checksum") String sha256Checksum,
            @JsonProperty("local_path") String localPath
    ) {}

    public record AiContextDto(
            @JsonProperty("post_id") String postId,
            @JsonProperty("post_text") String postText,
            @JsonProperty("recent_comments") List<AiContextCommentDto> recentComments,
            @JsonProperty("conversation_id") String conversationId,
            @JsonProperty("recent_messages") List<AiContextMessageDto> recentMessages,
            boolean complete
    ) {}

    public record AiModerationPayload(
            @JsonProperty("schema_version") String schemaVersion,
            @JsonProperty("request_id") String requestId,
            @JsonProperty("entity_type") String entityType,
            @JsonProperty("content_id") String contentId,
            @JsonProperty("content_revision") int contentRevision,
            String text,
            @JsonProperty("author_id") String authorId,
            @JsonProperty("parent_id") String parentId,
            @JsonProperty("parent_text") String parentText,
            @JsonProperty("mentioned_user_ids") List<String> mentionedUserIds,
            String timestamp,
            AiContextDto context,
            @JsonProperty("media_items") List<AiMediaItemDto> mediaItems
    ) {}

    // =========================================================================
    // Bộ DTO phản hồi Advisory từ Python AI Service (docs/04 Mục 9.4)
    // =========================================================================

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AiTargetEvidenceDto(
            @JsonProperty("target_user_id") String targetUserId,
            String method,
            String confidence
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AiSourceScoresDto(
            @JsonProperty("caption_or_text") Double captionOrText,
            Double ocr,
            @JsonProperty("visual_nsfw") Double visualNsfw,
            @JsonProperty("visual_violence") Double visualViolence
    ) {
        public Map<String, Object> toJsonMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("caption_or_text", captionOrText);
            map.put("ocr", ocr);
            map.put("visual_nsfw", visualNsfw);
            map.put("visual_violence", visualViolence);
            return map;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AiVisualSafetyDto(
            @JsonProperty("nsfw_score") Double nsfwScore,
            @JsonProperty("violence_score") Double violenceScore,
            List<String> labels,
            @JsonProperty("model_version") String modelVersion
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AiExtractedMediaDto(
            @JsonProperty("media_id") String mediaId,
            @JsonProperty("ocr_text") String ocrText,
            @JsonProperty("ocr_boxes") List<Map<String, Object>> ocrBoxes,
            @JsonProperty("visual_safety") AiVisualSafetyDto visualSafety
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record AiAdvisoryResponse(
            @JsonProperty("schema_version") String schemaVersion,
            @JsonProperty("request_id") String requestId,
            @JsonProperty("content_id") String contentId,
            @JsonProperty("model_version") String modelVersion,
            @JsonProperty("lexicon_version") String lexiconVersion,
            Double threshold,
            @JsonProperty("toxicity_score") Double toxicityScore,
            @JsonProperty("ai_label") String aiLabel,
            @JsonProperty("suggested_action") String suggestedAction,
            @JsonProperty("decision_authority") String decisionAuthority,
            @JsonProperty("target_evidence") AiTargetEvidenceDto targetEvidence,
            @JsonProperty("suspected_repeated_harassment") Boolean suspectedRepeatedHarassment,
            @JsonProperty("evidence_comment_ids") List<String> evidenceCommentIds,
            @JsonProperty("source_scores") AiSourceScoresDto sourceScores,
            @JsonProperty("extracted_media") List<AiExtractedMediaDto> extractedMedia,
            List<String> signals,
            String note,
            @JsonProperty("analyzed_at") String analyzedAt
    ) {}

    // Lý do job bị bỏ qua STALE_IGNORED theo chốt cứng RULE-A03 (dùng chung cho Pha 2 và Pha 3)
    public enum StaleReason {
        DELETED_OR_MISSING,
        REVISION_MISMATCH,
        HUMAN_DECISION_OVERRIDDEN
    }

    // Kết quả gom ngữ cảnh có cấu trúc phục vụ ModerationWorker (P3-03), Stale Guard (P3-04) và PolicyEngine (P3-05)
    public record BuiltModerationContext(
            AiModerationPayload payload,
            boolean multimodal,
            boolean hasMediaResolutionError,
            boolean revisionMismatch,
            boolean decisionVersionMismatch,
            StaleReason staleReason,
            int currentContentRevision,
            int currentDecisionVersion,
            String currentVisibilityStatus,
            boolean hasReportOrAppeal
    ) {
        public boolean isStale() {
            return staleReason != null || revisionMismatch || decisionVersionMismatch;
        }
    }
}
