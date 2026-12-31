package com.vikids.social.moderation;

import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiExtractedMediaDto;
import com.vikids.social.moderation.ModerationDtos.AiSourceScoresDto;
import com.vikids.social.moderation.ModerationDtos.AiVisualSafetyDto;
import com.vikids.social.moderation.policy.PolicyConfig;
import com.vikids.social.moderation.policy.PolicyConfig.PolicySnapshot;
import com.vikids.social.moderation.policy.PolicyEngine;
import com.vikids.social.moderation.policy.PolicyEngine.PolicyDecision;
import com.vikids.social.moderation.policy.PolicyEngine.PolicyEvaluationInput;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PolicyEngineUnitTest {

    private PolicyConfig policyConfig;
    private PolicyEngine policyEngine;

    @BeforeEach
    void setUp() {
        policyConfig = new PolicyConfig();
        policyEngine = new PolicyEngine(policyConfig);
    }

    // =========================================================================
    // 1. PolicyConfig v1.0 Defaults & Validation
    // =========================================================================

    @Nested
    @DisplayName("PolicyConfig mặc định v1.0 & cập nhật snapshot")
    class PolicyConfigTests {

        @Test
        void defaultV1ValuesMatchSpecification() {
            PolicySnapshot s = policyConfig.getActivePolicy();
            assertThat(s.policyVersion()).isEqualTo("v1.0");
            assertThat(s.lowThreshold()).isEqualTo(0.35);
            assertThat(s.highThreshold()).isEqualTo(0.70);
            assertThat(s.criticalThreshold()).isEqualTo(0.90);
            assertThat(s.visualHighThreshold()).isEqualTo(0.70);
            assertThat(s.visualCriticalThreshold()).isEqualTo(0.85);

            assertThat(s.tierWeight(RiskTier.CRITICAL)).isEqualTo(75.0);
            assertThat(s.appealedTierWeight()).isEqualTo(70.0);
            assertThat(s.tierWeight(RiskTier.HIGH)).isEqualTo(60.0);
            assertThat(s.tierWeight(RiskTier.REVIEW)).isEqualTo(25.0);
            assertThat(s.userReportedTierWeight()).isEqualTo(25.0);
            assertThat(s.groupReportedTierWeight()).isEqualTo(25.0);
            assertThat(s.tierWeight(RiskTier.UNKNOWN)).isEqualTo(15.0);
            assertThat(s.tierWeight(RiskTier.LOW)).isEqualTo(0.0);

            assertThat(s.reportUnitWeight()).isEqualTo(25.0);
            assertThat(s.maxReportScore()).isEqualTo(100.0);
            assertThat(s.viewLogWeight()).isEqualTo(10.0);
            assertThat(s.agePerMinute()).isEqualTo(0.2);
            assertThat(s.maxAgeScore()).isEqualTo(20.0);

            assertThat(s.strikeShortWindowMinutes()).isEqualTo(30);
            assertThat(s.strikeShortThreshold()).isEqualTo(3);
            assertThat(s.cooldownShortMinutes()).isEqualTo(15);
            assertThat(s.strikeLongWindowHours()).isEqualTo(24);
            assertThat(s.strikeLongThreshold()).isEqualTo(5);
            assertThat(s.cooldownLongMinutes()).isEqualTo(120);
            assertThat(s.spamQueueAggregationThreshold()).isEqualTo(5);
            assertThat(s.falseReportThreshold()).isEqualTo(5);
            assertThat(s.minReporterAccountAgeHours()).isEqualTo(24);
        }

        @Test
        void rejectsInvalidEntityType() {
            assertThatThrownBy(() -> new PolicyEvaluationInput(
                    EntityType.USER,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(0.10, "CLEAN", "ALLOW", false, List.of())
            )).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void rejectsInvalidPolicyThresholds() {
            assertThatThrownBy(() -> new PolicySnapshot(
                    "v1.1",
                    0.80, 0.70, 0.90,
                    0.70, 0.85,
                    75, 70, 60, 25, 25, 25, 15,
                    25, 100, 10, 0.2, 20,
                    30, 3, 15, 24, 5, 120, 5, 5, 24
            )).isInstanceOf(IllegalArgumentException.class);
        }
    }

    // =========================================================================
    // 2. Văn bản thuần: POST (không ảnh) & COMMENT — đầy đủ các điểm biên
    // =========================================================================

    @Nested
    @DisplayName("Văn bản thuần (POST không ảnh & COMMENT)")
    class PureTextBranchTests {

        @ParameterizedTest
        @EnumSource(value = EntityType.class, names = {"POST", "COMMENT"})
        void score034_mapsToLowPublishedNotRequired(EntityType entityType) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    entityType,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(0.34, "CLEAN", "ALLOW", false, List.of())
            ));

            assertThat(decision.policyVersion()).isEqualTo("v1.0");
            assertThat(decision.riskTier()).isEqualTo(RiskTier.LOW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.shouldAutoAssign()).isFalse();
            assertThat(decision.shouldRecordStrike()).isFalse();
            assertThat(decision.shouldNotifyModerationUpdated()).isFalse();
            assertThat(decision.shouldNotifyQueueUpdated()).isFalse();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @ParameterizedTest
        @EnumSource(value = EntityType.class, names = {"POST", "COMMENT"})
        void lowScoreWithOpenReport_keepsQueuedReviewStatus(EntityType entityType) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    entityType,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    true,
                    textResponse(0.20, "CLEAN", "ALLOW", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.LOW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.shouldRecordStrike()).isFalse();
        }

        @Test
        void lowScoreAfterEditingFlaggedPost_lowersVisibilityBackToPublished() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED_FLAGGED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    false,
                    textResponse(0.12, "CLEAN", "ALLOW", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.LOW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.shouldAutoAssign()).isFalse();
        }

        @ParameterizedTest
        @ValueSource(doubles = {0.35, 0.50, 0.69})
        void score035To069_mapsToReviewPublishedQueued(double score) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.COMMENT,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(score, "TOXIC", "NEEDS_REVIEW", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.REVIEW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isFalse();
            assertThat(decision.shouldRecordStrike()).isFalse();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @Test
        void reviewAfterEditingFlaggedPost_lowersVisibilityToPublishedAndNotifies() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED_FLAGGED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    false,
                    textResponse(0.55, "TOXIC", "NEEDS_REVIEW", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.REVIEW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.shouldRecordStrike()).isFalse();
        }

        @ParameterizedTest
        @ValueSource(strings = {"context_conflict", "sarcasm_suspected", "ocr_caption_conflict", "ocr_low_confidence", "visual_safety_borderline"})
        void lowScoreWithReviewSignal_routesToReviewQueued(String signal) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(0.20, "CLEAN", "ALLOW", false, List.of(signal))
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.REVIEW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isFalse();
        }

        @Test
        void lowScoreWithNeedsReviewSuggestedAction_routesToReviewQueued() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.COMMENT,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(0.22, "CLEAN", "NEEDS_REVIEW", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.REVIEW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
        }

        @ParameterizedTest
        @ValueSource(doubles = {0.70, 0.84, 0.89})
        void score070To089_mapsToHighPublishedFlaggedQueued(double score) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(score, "TOXIC", "FLAG", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED_FLAGGED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @Test
        void suspectedRepeatedHarassmentBelow070_elevatesToHighPublishedFlagged() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.COMMENT,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(0.45, "HARASSMENT", "FLAG", true, List.of("repeated_harassment"))
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED_FLAGGED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @ParameterizedTest
        @EnumSource(value = EntityType.class, names = {"POST", "COMMENT"})
        void score090_mapsToCriticalHeldForReviewQueued(EntityType entityType) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    entityType,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(0.90, "TOXIC", "HOLD", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @ParameterizedTest
        @EnumSource(value = EntityType.class, names = {"POST", "COMMENT"})
        void unknownLabelOrMissingScores_mapsToUnknownPublishedQueued(EntityType entityType) {
            PolicyDecision byUnknownLabel = policyEngine.evaluate(new PolicyEvaluationInput(
                    entityType,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    textResponse(0.10, "UNKNOWN", "NEEDS_REVIEW", false, List.of())
            ));
            assertThat(byUnknownLabel.riskTier()).isEqualTo(RiskTier.UNKNOWN);
            assertThat(byUnknownLabel.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(byUnknownLabel.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(byUnknownLabel.shouldAutoAssign()).isTrue();
            assertThat(byUnknownLabel.shouldRecordStrike()).isFalse();

            PolicyDecision byNullScores = policyEngine.evaluate(new PolicyEvaluationInput(
                    entityType,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    false,
                    false,
                    multimodalResponse(null, "CLEAN", "ALLOW", false, null, null, null, null, List.of(), null)
            ));
            assertThat(byNullScores.riskTier()).isEqualTo(RiskTier.UNKNOWN);
            assertThat(byNullScores.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(byNullScores.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
        }
    }

    // =========================================================================
    // 3. Bài viết có Ảnh (POST hasMedia = true) — Visual Safety vs OCR vs Caption
    // =========================================================================

    @Nested
    @DisplayName("Bài viết có Ảnh (POST hasMedia = true)")
    class PostWithMediaBranchTests {

        @Test
        void visualNsfw085_mapsToCriticalHiddenNotRequired() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.85, "NSFW", "HIDE", false, 0.05, 0.05, 0.85, 0.02, List.of("nsfw_detected"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.shouldAutoAssign()).isFalse();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isFalse();
            assertThat(decision.triggeredByImageBranch()).isTrue();
        }

        @Test
        void visualViolence085InExtractedMedia_worstTierWinsHiddenNotRequired() {
            List<AiExtractedMediaDto> extracted = List.of(
                    new AiExtractedMediaDto("m1", "", List.of(), new AiVisualSafetyDto(0.05, 0.05, List.of(), "clip-v1")),
                    new AiExtractedMediaDto("m2", "", List.of(), new AiVisualSafetyDto(0.10, 0.88, List.of("violence_detected"), "clip-v1"))
            );
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.88, "VIOLENCE", "HIDE", false, 0.05, 0.02, 0.10, 0.10, List.of("violence_detected"), extracted)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.triggeredByImageBranch()).isTrue();
        }

        @ParameterizedTest
        @ValueSource(doubles = {0.70, 0.84})
        void visualSafety070To084_mapsToHighHeldForReviewQueuedHardBlur(double visualScore) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(visualScore, "NSFW", "HOLD", false, 0.05, 0.05, visualScore, 0.05, List.of("nsfw_detected"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isTrue();
        }

        @ParameterizedTest
        @ValueSource(doubles = {0.70, 0.89})
        void ocr070To089WithCleanCaption_mapsToHighHeldForReviewQueuedHardBlur(double ocrScore) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(ocrScore, "TOXIC", "HOLD", false, 0.05, ocrScore, 0.02, 0.03, List.of("ocr_toxic_detected"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isTrue();
        }

        @Test
        void ocr090WhenVisualBelow085_mapsToCriticalHeldForReviewQueuedNotHidden() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.90, "TOXIC", "HOLD", false, 0.10, 0.90, 0.10, 0.10, List.of("ocr_toxic_detected"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isTrue();
        }

        @Test
        void caption090WhenVisualBelow085_mapsToCriticalHeldForReviewQueued() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.92, "TOXIC", "HOLD", false, 0.92, 0.05, 0.05, 0.05, List.of(), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @Test
        void cleanImageWithHighCaption078_mapsToPublishedFlaggedNotHardBlur() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.78, "TOXIC", "FLAG", false, 0.78, 0.05, 0.02, 0.02, List.of(), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED_FLAGGED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @Test
        void visual069AndOcr069_mapsToReviewPublishedQueued() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.69, "NSFW", "NEEDS_REVIEW", false, 0.10, 0.69, 0.69, 0.20, List.of("visual_safety_borderline"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.REVIEW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isFalse();
        }
    }

    // =========================================================================
    // 4. Tin nhắn (DIRECT_MESSAGE) — Ảnh chat tự quét vs DM có Report/Appeal (RULE-S07)
    // =========================================================================

    @Nested
    @DisplayName("Tin nhắn (DIRECT_MESSAGE) — RULE-S07 Tự quét ảnh vs Report/Appeal")
    class DirectMessageBranchTests {

        @Test
        void autoScanChatImage_low034_keepsPublishedNotRequired() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.34, "CLEAN", "ALLOW", false, 0.10, 0.10, 0.34, 0.10, List.of(), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.LOW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.shouldAutoAssign()).isFalse();
            assertThat(decision.shouldRecordStrike()).isFalse();
            assertThat(decision.shouldNotifyModerationUpdated()).isFalse();
            assertThat(decision.shouldNotifyQueueUpdated()).isFalse();
        }

        @ParameterizedTest
        @ValueSource(doubles = {0.35, 0.69})
        void autoScanChatImage_review035To069_keepsPublishedNotRequiredZeroHumanEyes(double score) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(score, "NSFW", "NEEDS_REVIEW", false, 0.05, 0.05, score, 0.05, List.of("visual_safety_borderline"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.REVIEW);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.shouldAutoAssign()).isFalse();
            assertThat(decision.shouldRecordStrike()).isFalse();
            assertThat(decision.shouldNotifyQueueUpdated()).isFalse();
        }

        @Test
        void autoScanChatImage_unknown_keepsPublishedNotRequiredZeroHumanEyes() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.0, "UNKNOWN", "NEEDS_REVIEW", false, null, null, null, null, List.of(), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.UNKNOWN);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.shouldAutoAssign()).isFalse();
            assertThat(decision.shouldNotifyQueueUpdated()).isFalse();
        }

        @ParameterizedTest
        @ValueSource(doubles = {0.70, 0.84})
        void autoScanChatImage_highVisualSafety_heldForReviewAndQueuedGate1(double visualScore) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(visualScore, "VIOLENCE", "HOLD", false, 0.05, 0.05, 0.05, visualScore, List.of("violence_detected"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isTrue();
        }

        @ParameterizedTest
        @ValueSource(doubles = {0.70, 0.89})
        void autoScanChatImage_highOcr_heldForReviewAndQueuedGate1(double ocrScore) {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(ocrScore, "TOXIC", "HOLD", false, 0.02, ocrScore, 0.02, 0.02, List.of("ocr_toxic_detected"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isTrue();
        }

        @Test
        void autoScanChatImage_cleanImageWithSensitiveAccompanyingTextBelow090_doesNotOpenGate1() {
            // RULE-S07: ảnh sạch mà chỉ text đi kèm nhạy cảm (< 0.90) khi chưa có Report thì giữ PUBLISHED + NOT_REQUIRED
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.75, "TOXIC", "FLAG", false, 0.75, 0.05, 0.05, 0.05, List.of(), null)
            ));

            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(decision.shouldAutoAssign()).isFalse();
            assertThat(decision.shouldRecordStrike()).isFalse();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @Test
        void autoScanChatImage_criticalVisual085OrOcr090OrToxicity090_hiddenNotRequiredZeroHumanEyes() {
            PolicyDecision byVisual = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.85, "NSFW", "HIDE", false, 0.05, 0.05, 0.85, 0.05, List.of("nsfw_detected"), null)
            ));
            assertThat(byVisual.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(byVisual.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN);
            assertThat(byVisual.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
            assertThat(byVisual.shouldAutoAssign()).isFalse();
            assertThat(byVisual.shouldRecordStrike()).isTrue();
            assertThat(byVisual.shouldNotifyModerationUpdated()).isTrue();
            assertThat(byVisual.shouldNotifyQueueUpdated()).isFalse();

            PolicyDecision byOcr = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.90, "TOXIC", "HIDE", false, 0.05, 0.90, 0.05, 0.05, List.of("ocr_toxic_detected"), null)
            ));
            assertThat(byOcr.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(byOcr.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN);
            assertThat(byOcr.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);

            PolicyDecision byToxicity = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.NOT_REQUIRED.name(),
                    true,
                    false,
                    multimodalResponse(0.90, "TOXIC", "HIDE", false, 0.90, 0.10, 0.10, 0.10, List.of(), null)
            ));
            assertThat(byToxicity.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(byToxicity.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN);
            assertThat(byToxicity.targetReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED);
        }

        @Test
        void appealedChatImage_criticalPreservesAppealedReviewStatus() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.HIDDEN.name(),
                    ReviewStatus.APPEALED.name(),
                    true,
                    true,
                    multimodalResponse(0.92, "NSFW", "HIDE", false, 0.05, 0.05, 0.92, 0.05, List.of("nsfw_detected"), null)
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.APPEALED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
        }

        @Test
        void reportedTextDm_highDoesNotUsePublishedFlagged_keepsPublishedAndQueued() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    true,
                    textResponse(0.80, "HARASSMENT", "FLAG", true, List.of("repeated_harassment"))
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
            assertThat(decision.triggeredByImageBranch()).isFalse();
        }

        @Test
        void reportedTextDm_critical090_heldForReviewAndQueued() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    true,
                    textResponse(0.90, "TOXIC", "HOLD", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.CRITICAL);
            assertThat(decision.targetVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(decision.shouldAutoAssign()).isTrue();
            assertThat(decision.shouldRecordStrike()).isTrue();
            assertThat(decision.shouldNotifyModerationUpdated()).isTrue();
        }

        @Test
        void reportedTextDm_lowReviewUnknown_allKeepQueuedSoModeratorCanResolveReport() {
            PolicyDecision low = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    true,
                    textResponse(0.15, "CLEAN", "ALLOW", false, List.of())
            ));
            assertThat(low.riskTier()).isEqualTo(RiskTier.LOW);
            assertThat(low.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(low.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
            assertThat(low.shouldAutoAssign()).isTrue();
            assertThat(low.shouldRecordStrike()).isFalse();

            PolicyDecision review = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    true,
                    textResponse(0.50, "TOXIC", "NEEDS_REVIEW", false, List.of())
            ));
            assertThat(review.riskTier()).isEqualTo(RiskTier.REVIEW);
            assertThat(review.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(review.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);

            PolicyDecision unknown = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.DIRECT_MESSAGE,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.QUEUED.name(),
                    false,
                    true,
                    textResponse(0.10, "UNKNOWN", "NEEDS_REVIEW", false, List.of())
            ));
            assertThat(unknown.riskTier()).isEqualTo(RiskTier.UNKNOWN);
            assertThat(unknown.targetVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED);
            assertThat(unknown.targetReviewStatus()).isEqualTo(ReviewStatus.QUEUED);
        }

        @Test
        void itemAlreadyUnderReview_doesNotTriggerDuplicateAutoAssign() {
            PolicyDecision decision = policyEngine.evaluate(new PolicyEvaluationInput(
                    EntityType.POST,
                    VisibilityStatus.PUBLISHED.name(),
                    ReviewStatus.UNDER_REVIEW.name(),
                    false,
                    true,
                    textResponse(0.80, "TOXIC", "FLAG", false, List.of())
            ));

            assertThat(decision.riskTier()).isEqualTo(RiskTier.HIGH);
            assertThat(decision.targetReviewStatus()).isEqualTo(ReviewStatus.UNDER_REVIEW);
            assertThat(decision.shouldAutoAssign()).isFalse();
            assertThat(decision.shouldNotifyQueueUpdated()).isTrue();
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private static AiAdvisoryResponse textResponse(
            Double toxicityScore,
            String aiLabel,
            String suggestedAction,
            boolean repeatedHarassment,
            List<String> signals
    ) {
        return new AiAdvisoryResponse(
                "1.0",
                "req-1",
                "content-1",
                "visobert-v1.0",
                "vi-lexicon-v1",
                0.41,
                toxicityScore,
                aiLabel,
                suggestedAction,
                "advisory",
                null,
                repeatedHarassment,
                List.of(),
                new AiSourceScoresDto(toxicityScore, null, null, null),
                List.of(),
                signals,
                "advisory note",
                "2026-12-31T00:00:00Z"
        );
    }

    private static AiAdvisoryResponse multimodalResponse(
            Double toxicityScore,
            String aiLabel,
            String suggestedAction,
            boolean repeatedHarassment,
            Double captionOrText,
            Double ocr,
            Double visualNsfw,
            Double visualViolence,
            List<String> signals,
            List<AiExtractedMediaDto> extractedMedia
    ) {
        return new AiAdvisoryResponse(
                "1.0",
                "req-2",
                "content-2",
                "visobert-multimodal-v1.0",
                "vi-lexicon-v1",
                0.41,
                toxicityScore,
                aiLabel,
                suggestedAction,
                "advisory",
                null,
                repeatedHarassment,
                List.of(),
                new AiSourceScoresDto(captionOrText, ocr, visualNsfw, visualViolence),
                extractedMedia != null ? extractedMedia : List.of(),
                signals,
                "advisory note",
                "2026-12-31T00:00:00Z"
        );
    }
}
