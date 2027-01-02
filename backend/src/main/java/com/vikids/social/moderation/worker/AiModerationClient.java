package com.vikids.social.moderation.worker;

import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.ModerationDtos.AiModerationRequest;
import com.vikids.social.moderation.ModerationDtos.AiModerationResponse;
import com.vikids.social.moderation.ModerationDtos.AiSourceScoresDto;
import org.slf4j.MDC;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

// HTTP client nội bộ gọi Python AI Service (advisory-only - RULE-A01, Bearer Token - RULE-S03, X-Request-Id - RULE-P01)
@Component
public class AiModerationClient {

    public static final String ADVISORY_AUTHORITY = "advisory";
    public static final String PATH_LEGACY_MODERATE = "/api/v1/moderate";
    public static final String PATH_MODERATE_TEXT = "/api/v1/moderate/text";
    public static final String PATH_MODERATE_MULTIMODAL = "/api/v1/moderate/multimodal";

    private final RestClient aiRestClient;
    private final ViKidsProperties properties;

    public AiModerationClient(RestClient aiRestClient, ViKidsProperties properties) {
        this.aiRestClient = aiRestClient;
        this.properties = properties;
    }

    public Map<String, Object> checkHealth() {
        try {
            Map<String, Object> response = aiRestClient.get()
                    .uri("/health")
                    .header(RequestIdFilter.HEADER_REQUEST_ID, resolveRequestId(null))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {});
            return response != null ? response : Map.of("status", "unknown");
        } catch (Exception ex) {
            return Map.of("status", "unreachable");
        }
    }

    // Tương thích ngược cho ModerationPreviewController (Chặng 1 - local/dev)
    public AiModerationResponse moderate(AiModerationRequest request) {
        String requestId = resolveRequestId(request != null ? request.requestId() : null);
        return aiRestClient.post()
                .uri(PATH_LEGACY_MODERATE)
                .header(HttpHeaders.AUTHORIZATION, bearerToken())
                .header(RequestIdFilter.HEADER_REQUEST_ID, requestId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(request)
                .retrieve()
                .body(AiModerationResponse.class);
    }

    // Gọi nhánh kiểm duyệt văn bản & ngữ cảnh hội thoại (docs/04 Mục 9.2)
    public AiAdvisoryResponse moderateText(AiModerationPayload payload) {
        return invokeAdvisoryEndpoint(PATH_MODERATE_TEXT, payload);
    }

    // Sẵn sàng cho nhánh kiểm duyệt đa phương thức Caption + OCR + Visual Safety ở Chặng 6 (docs/04 Mục 9.3)
    public AiAdvisoryResponse moderateMultimodal(AiModerationPayload payload) {
        return invokeAdvisoryEndpoint(PATH_MODERATE_MULTIMODAL, payload);
    }

    public AiAdvisoryResponse moderate(AiModerationPayload payload, boolean multimodal) {
        return multimodal ? moderateMultimodal(payload) : moderateText(payload);
    }

    private AiAdvisoryResponse invokeAdvisoryEndpoint(String path, AiModerationPayload payload) {
        Objects.requireNonNull(payload, "payload không được null");
        String requestId = resolveRequestId(payload.requestId());

        try {
            AiAdvisoryResponse response = aiRestClient.post()
                    .uri(path)
                    .header(HttpHeaders.AUTHORIZATION, bearerToken())
                    .header(RequestIdFilter.HEADER_REQUEST_ID, requestId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(AiAdvisoryResponse.class);

            return validateAdvisoryResponse(response, path);
        } catch (AiModerationException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            int statusCode = ex.getStatusCode().value();
            boolean retryable = statusCode >= 500 || statusCode == 408 || statusCode == 429;
            throw new AiModerationException(
                    "AI Service trả lỗi HTTP " + statusCode + " tại " + path,
                    ex,
                    retryable
            );
        } catch (ResourceAccessException ex) {
            throw new AiModerationException(
                    "Không thể kết nối hoặc quá thời gian chờ AI Service tại " + path + ": " + ex.getMessage(),
                    ex,
                    true
            );
        } catch (RestClientException ex) {
            throw new AiModerationException(
                    "Lỗi giao tiếp với AI Service tại " + path + ": " + ex.getMessage(),
                    ex,
                    true
            );
        }
    }

    // Kiểm tra fail-closed phản hồi từ AI Service để bảo vệ bất biến Advisory-Only AI (RULE-A01)
    private AiAdvisoryResponse validateAdvisoryResponse(AiAdvisoryResponse response, String path) {
        if (response == null) {
            throw new AiModerationException("AI Service trả body rỗng tại " + path, null, true);
        }
        if (!ADVISORY_AUTHORITY.equals(response.decisionAuthority())) {
            throw new AiModerationException(
                    "Phản hồi AI vi phạm bất biến decision_authority='advisory': " + response.decisionAuthority(),
                    null,
                    true
            );
        }
        validateScoreInRange("toxicity_score", response.toxicityScore(), true);
        if (response.threshold() != null) {
            validateScoreInRange("threshold", response.threshold(), false);
        }
        if (response.modelVersion() == null || response.modelVersion().isBlank()) {
            throw new AiModerationException("Phản hồi AI thiếu model_version tại " + path, null, true);
        }
        if (response.aiLabel() == null || response.aiLabel().isBlank()) {
            throw new AiModerationException("Phản hồi AI thiếu ai_label tại " + path, null, true);
        }
        if (response.suggestedAction() == null || response.suggestedAction().isBlank()) {
            throw new AiModerationException("Phản hồi AI thiếu suggested_action tại " + path, null, true);
        }
        AiSourceScoresDto scores = response.sourceScores();
        if (scores != null) {
            validateScoreInRange("source_scores.caption_or_text", scores.captionOrText(), false);
            validateScoreInRange("source_scores.ocr", scores.ocr(), false);
            validateScoreInRange("source_scores.visual_nsfw", scores.visualNsfw(), false);
            validateScoreInRange("source_scores.visual_violence", scores.visualViolence(), false);
        }
        return response;
    }

    private void validateScoreInRange(String fieldName, Double value, boolean required) {
        if (value == null) {
            if (required) {
                throw new AiModerationException("Phản hồi AI thiếu trường bắt buộc " + fieldName, null, true);
            }
            return;
        }
        if (!Double.isFinite(value) || value < 0.0 || value > 1.0) {
            throw new AiModerationException(
                    "Giá trị " + fieldName + " ngoài khoảng [0.0, 1.0]: " + value,
                    null,
                    true
            );
        }
    }

    private String bearerToken() {
        return "Bearer " + properties.ai().token();
    }

    private String resolveRequestId(String explicitRequestId) {
        if (explicitRequestId != null && !explicitRequestId.isBlank()) {
            return explicitRequestId.trim();
        }
        String mdcRequestId = MDC.get(RequestIdFilter.MDC_KEY);
        if (mdcRequestId != null && !mdcRequestId.isBlank()) {
            return mdcRequestId.trim();
        }
        return UUID.randomUUID().toString();
    }

    public static class AiModerationException extends RuntimeException {
        private final boolean retryable;

        public AiModerationException(String message, Throwable cause, boolean retryable) {
            super(message, cause);
            this.retryable = retryable;
        }

        public boolean isRetryable() {
            return retryable;
        }
    }
}
