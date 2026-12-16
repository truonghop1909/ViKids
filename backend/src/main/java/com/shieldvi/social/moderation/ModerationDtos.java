package com.shieldvi.social.moderation;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.List;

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
}
