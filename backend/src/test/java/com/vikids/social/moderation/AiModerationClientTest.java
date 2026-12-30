package com.vikids.social.moderation;

import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiContextDto;
import com.vikids.social.moderation.ModerationDtos.AiMediaItemDto;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.worker.AiModerationClient;
import com.vikids.social.moderation.worker.AiModerationClient.AiModerationException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withBadRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class AiModerationClientTest {

    private static final String BASE_URL = "http://127.0.0.1:8000";
    private static final String INTERNAL_TOKEN = "vikids-test-internal-token-32-chars-min";

    private MockRestServiceServer mockServer;
    private AiModerationClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
        mockServer = MockRestServiceServer.bindTo(builder).build();

        ViKidsProperties properties = new ViKidsProperties(
                new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                new ViKidsProperties.Ai(BASE_URL, INTERNAL_TOKEN, 3000, 15000),
                new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                new ViKidsProperties.Jwt("test-secret-at-least-32-bytes-long", 86400),
                new ViKidsProperties.Security(5, 15),
                new ViKidsProperties.RateLimit(true, 5, 3),
                new ViKidsProperties.ProfanityMask(true),
                new ViKidsProperties.Media("../storage/uploads", 20_971_520L, 5_242_880L, 12_000, 50_000_000L, 24, "0 0 3 * * *")
        );
        client = new AiModerationClient(builder.build(), properties);
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
    }

    @Test
    void moderateText_sendsBearerAndRequestIdAndParsesFullAdvisoryResponse() {
        String requestId = "550e8400-e29b-41d4-a716-446655440000";
        AiModerationPayload payload = samplePayload(requestId, List.of());

        String responseJson = """
                {
                  "schema_version": "1.0",
                  "request_id": "550e8400-e29b-41d4-a716-446655440000",
                  "content_id": "comment-uuid",
                  "model_version": "visobert-v1.1",
                  "lexicon_version": "vi-lexicon-v1",
                  "threshold": 0.41,
                  "toxicity_score": 0.82,
                  "ai_label": "TOXIC",
                  "suggested_action": "NEEDS_REVIEW",
                  "decision_authority": "advisory",
                  "target_evidence": {
                    "target_user_id": "target-user-uuid",
                    "method": "platform_mention",
                    "confidence": "high"
                  },
                  "suspected_repeated_harassment": false,
                  "evidence_comment_ids": ["prev-1"],
                  "source_scores": {
                    "caption_or_text": 0.82,
                    "ocr": null,
                    "visual_nsfw": null,
                    "visual_violence": null
                  },
                  "extracted_media": [],
                  "signals": ["directed_insult_candidate", "slang_detected"],
                  "note": "Advisory only",
                  "analyzed_at": "2026-12-16T09:40:01Z"
                }
                """;

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN))
                .andExpect(header(RequestIdFilter.HEADER_REQUEST_ID, requestId))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

        AiAdvisoryResponse response = client.moderate(payload, false);

        mockServer.verify();
        assertThat(response.decisionAuthority()).isEqualTo("advisory");
        assertThat(response.modelVersion()).isEqualTo("visobert-v1.1");
        assertThat(response.lexiconVersion()).isEqualTo("vi-lexicon-v1");
        assertThat(response.toxicityScore()).isEqualTo(0.82);
        assertThat(response.targetEvidence().targetUserId()).isEqualTo("target-user-uuid");
        assertThat(response.sourceScores().captionOrText()).isEqualTo(0.82);
        assertThat(response.sourceScores().ocr()).isNull();
        assertThat(response.signals()).containsExactly("directed_insult_candidate", "slang_detected");
    }

    @Test
    void moderateMultimodal_routesToMultimodalEndpointAndParsesExtractedMedia() {
        String requestId = "660e8400-e29b-41d4-a716-446655440001";
        AiModerationPayload payload = samplePayload(
                requestId,
                List.of(new AiMediaItemDto("media-1", "IMAGE", "sha256abc", "/tmp/img.jpg"))
        );

        String responseJson = """
                {
                  "schema_version": "1.0",
                  "request_id": "660e8400-e29b-41d4-a716-446655440001",
                  "content_id": "post-uuid",
                  "model_version": "visobert-v1.1",
                  "lexicon_version": "vi-lexicon-v1",
                  "threshold": 0.41,
                  "toxicity_score": 0.78,
                  "ai_label": "NSFW",
                  "suggested_action": "HOLD",
                  "decision_authority": "advisory",
                  "source_scores": {
                    "caption_or_text": 0.12,
                    "ocr": 0.20,
                    "visual_nsfw": 0.78,
                    "visual_violence": 0.05
                  },
                  "extracted_media": [
                    {
                      "media_id": "media-1",
                      "ocr_text": "hello",
                      "ocr_boxes": [],
                      "visual_safety": {
                        "nsfw_score": 0.78,
                        "violence_score": 0.05,
                        "labels": ["nsfw"],
                        "model_version": "clip-vit-b32"
                      }
                    }
                  ],
                  "signals": ["nsfw_detected"],
                  "note": "Advisory only",
                  "analyzed_at": "2026-12-16T09:40:01Z"
                }
                """;

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_MULTIMODAL))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header(HttpHeaders.AUTHORIZATION, "Bearer " + INTERNAL_TOKEN))
                .andExpect(header(RequestIdFilter.HEADER_REQUEST_ID, requestId))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));

        AiAdvisoryResponse response = client.moderate(payload, true);

        mockServer.verify();
        assertThat(response.sourceScores().visualNsfw()).isEqualTo(0.78);
        assertThat(response.extractedMedia()).hasSize(1);
        assertThat(response.extractedMedia().getFirst().visualSafety().nsfwScore()).isEqualTo(0.78);
    }

    @Test
    void moderateText_rejectsFailClosedWhenDecisionAuthorityIsNotAdvisory() {
        String requestId = "770e8400-e29b-41d4-a716-446655440002";
        AiModerationPayload payload = samplePayload(requestId, List.of());

        String invalidJson = """
                {
                  "schema_version": "1.0",
                  "request_id": "770e8400-e29b-41d4-a716-446655440002",
                  "content_id": "comment-uuid",
                  "model_version": "visobert-v1.1",
                  "toxicity_score": 0.5,
                  "ai_label": "TOXIC",
                  "suggested_action": "HIDE",
                  "decision_authority": "final",
                  "signals": [],
                  "analyzed_at": "2026-12-16T09:40:01Z"
                }
                """;

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andRespond(withSuccess(invalidJson, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.moderateText(payload))
                .isInstanceOf(AiModerationException.class)
                .hasMessageContaining("decision_authority='advisory'");
    }

    @Test
    void moderateText_rejectsFailClosedWhenToxicityScoreOutOfRange() {
        String requestId = "880e8400-e29b-41d4-a716-446655440003";
        AiModerationPayload payload = samplePayload(requestId, List.of());

        String invalidJson = """
                {
                  "schema_version": "1.0",
                  "request_id": "880e8400-e29b-41d4-a716-446655440003",
                  "content_id": "comment-uuid",
                  "model_version": "visobert-v1.1",
                  "toxicity_score": 1.25,
                  "ai_label": "TOXIC",
                  "suggested_action": "HOLD",
                  "decision_authority": "advisory",
                  "signals": [],
                  "analyzed_at": "2026-12-16T09:40:01Z"
                }
                """;

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andRespond(withSuccess(invalidJson, MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.moderateText(payload))
                .isInstanceOf(AiModerationException.class)
                .hasMessageContaining("toxicity_score");
    }

    @Test
    void moderateText_marksHttp5xxAsRetryableAiModerationException() {
        String requestId = "990e8400-e29b-41d4-a716-446655440004";
        AiModerationPayload payload = samplePayload(requestId, List.of());

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andRespond(withServerError());

        assertThatThrownBy(() -> client.moderateText(payload))
                .isInstanceOf(AiModerationException.class)
                .satisfies(ex -> assertThat(((AiModerationException) ex).isRetryable()).isTrue());
    }

    @Test
    void moderateText_marksHttp400And422AsNonRetryableAiModerationException() {
        AiModerationPayload payload = samplePayload("aa0e8400-e29b-41d4-a716-446655440005", List.of());

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andRespond(withBadRequest());

        assertThatThrownBy(() -> client.moderateText(payload))
                .isInstanceOf(AiModerationException.class)
                .hasMessageContaining("HTTP 400")
                .satisfies(ex -> assertThat(((AiModerationException) ex).isRetryable()).isFalse());

        mockServer.reset();
        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andRespond(withStatus(HttpStatus.UNPROCESSABLE_ENTITY));

        assertThatThrownBy(() -> client.moderateText(payload))
                .isInstanceOf(AiModerationException.class)
                .hasMessageContaining("HTTP 422")
                .satisfies(ex -> assertThat(((AiModerationException) ex).isRetryable()).isFalse());
    }

    @Test
    void moderateText_marksResourceAccessTimeoutAsRetryableAiModerationException() {
        AiModerationPayload payload = samplePayload("bb0e8400-e29b-41d4-a716-446655440006", List.of());

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andRespond(request -> {
                    throw new SocketTimeoutException("Read timed out");
                });

        assertThatThrownBy(() -> client.moderateText(payload))
                .isInstanceOf(AiModerationException.class)
                .hasCauseInstanceOf(ResourceAccessException.class)
                .satisfies(ex -> assertThat(((AiModerationException) ex).isRetryable()).isTrue());
    }

    @Test
    void moderateText_fallsBackToMdcRequestIdWhenPayloadRequestIdIsNullOrBlank() {
        String mdcRequestId = "cc0e8400-e29b-41d4-a716-446655440007";
        String responseJson = """
                {
                  "schema_version": "1.0",
                  "request_id": "cc0e8400-e29b-41d4-a716-446655440007",
                  "content_id": "comment-uuid",
                  "model_version": "visobert-v1.1",
                  "toxicity_score": 0.1,
                  "ai_label": "CLEAN",
                  "suggested_action": "ALLOW",
                  "decision_authority": "advisory",
                  "signals": [],
                  "analyzed_at": "2026-12-16T09:40:01Z"
                }
                """;

        MDC.put(RequestIdFilter.MDC_KEY, mdcRequestId);

        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andExpect(header(RequestIdFilter.HEADER_REQUEST_ID, mdcRequestId))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));
        client.moderateText(samplePayload(null, List.of()));
        mockServer.verify();

        mockServer.reset();
        mockServer.expect(requestTo(BASE_URL + AiModerationClient.PATH_MODERATE_TEXT))
                .andExpect(header(RequestIdFilter.HEADER_REQUEST_ID, mdcRequestId))
                .andRespond(withSuccess(responseJson, MediaType.APPLICATION_JSON));
        client.moderateText(samplePayload("   ", List.of()));
        mockServer.verify();
    }

    private static AiModerationPayload samplePayload(String requestId, List<AiMediaItemDto> mediaItems) {
        return new AiModerationPayload(
                "1.0",
                requestId,
                "COMMENT",
                "comment-uuid",
                1,
                "Nội dung kiểm thử",
                "author-uuid",
                null,
                null,
                List.of(),
                "2026-12-16T09:40:00Z",
                new AiContextDto("post-uuid", "Bài gốc", List.of(), null, List.of(), true),
                mediaItems
        );
    }
}
