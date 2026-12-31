package com.vikids.social.moderation.policy;

import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiExtractedMediaDto;
import com.vikids.social.moderation.ModerationDtos.AiSourceScoresDto;
import com.vikids.social.moderation.ModerationDtos.AiVisualSafetyDto;
import com.vikids.social.moderation.policy.PolicyConfig.PolicySnapshot;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

// Policy Engine xác định (policy_version = "v1.0", 5 mức LOW/REVIEW/HIGH/CRITICAL/UNKNOWN):
// chuyển đổi Advisory Output từ AI Service sang quyết định hiển thị & hàng chờ tuân thủ RULE-A01, RULE-A05, RULE-S07
@Service
public class PolicyEngine {

    private static final String AI_LABEL_CLEAN = "CLEAN";
    private static final String AI_LABEL_UNKNOWN = "UNKNOWN";
    private static final String SUGGESTED_ACTION_NEEDS_REVIEW = "NEEDS_REVIEW";

    // Các tín hiệu mâu thuẫn ngữ cảnh / ảnh vùng xám buộc chuyển REVIEW để Kiểm duyệt viên người Việt thẩm định (RULE-A05)
    private static final Set<String> REVIEW_TRIGGER_SIGNALS = Set.of(
            "context_conflict",
            "sarcasm_suspected",
            "sarcasm",
            "ocr_caption_conflict",
            "ocr_low_confidence",
            "visual_safety_borderline",
            "lexicon_hit",
            "lexicon_hit_severe",
            "severe_lexicon_hit"
    );

    public record PolicyEvaluationInput(
            EntityType entityType,
            String currentVisibilityStatus,
            String currentReviewStatus,
            boolean hasMedia,
            boolean hasReportOrAppeal,
            AiAdvisoryResponse aiResponse
    ) {
        public PolicyEvaluationInput {
            Objects.requireNonNull(entityType, "entityType không được null");
            if (entityType != EntityType.POST
                    && entityType != EntityType.COMMENT
                    && entityType != EntityType.DIRECT_MESSAGE) {
                throw new IllegalArgumentException(
                        "PolicyEngine chỉ áp dụng cho POST, COMMENT hoặc DIRECT_MESSAGE: " + entityType
                );
            }
        }
    }

    public record PolicyDecision(
            String policyVersion,
            RiskTier riskTier,
            VisibilityStatus targetVisibilityStatus,
            ReviewStatus targetReviewStatus,
            boolean shouldAutoAssign,
            boolean shouldNotifyModerationUpdated,
            boolean shouldNotifyQueueUpdated,
            boolean shouldRecordStrike,
            String reason,
            boolean triggeredByImageBranch
    ) {}

    private record ExtractedScores(
            Double toxicityScore,
            Double captionOrText,
            Double ocrScore,
            Double visualNsfw,
            Double visualViolence,
            Double maxVisualScore,
            boolean hasAnyValidScore
    ) {}

    private final PolicyConfig policyConfig;

    public PolicyEngine(PolicyConfig policyConfig) {
        this.policyConfig = Objects.requireNonNull(policyConfig, "policyConfig không được null");
    }

    public PolicyDecision evaluate(PolicyEvaluationInput input) {
        Objects.requireNonNull(input, "input không được null");
        PolicySnapshot policy = policyConfig.getActivePolicy();

        VisibilityStatus currentVisibility = parseVisibilityOrDefault(
                input.currentVisibilityStatus(),
                VisibilityStatus.PUBLISHED
        );
        ReviewStatus currentReview = parseReviewOrDefault(
                input.currentReviewStatus(),
                ReviewStatus.NOT_REQUIRED
        );
        // COMMENT không gắn media_files theo thiết kế CSDL (V2)
        boolean effectiveHasMedia = input.entityType() != EntityType.COMMENT && input.hasMedia();

        AiAdvisoryResponse response = input.aiResponse();
        if (response == null) {
            return buildUnknownDecision(input, policy, currentVisibility, currentReview, "Phản hồi AI rỗng; giữ nguyên hiển thị và áp dụng fallback UNKNOWN");
        }

        String aiLabel = normalizeUpper(response.aiLabel());
        String suggestedAction = normalizeUpper(response.suggestedAction());
        boolean repeatedHarassment = Boolean.TRUE.equals(response.suspectedRepeatedHarassment());
        Set<String> signals = normalizeSignals(response.signals());
        ExtractedScores scores = extractScores(response, effectiveHasMedia);

        // Nếu AI trả ai_label = UNKNOWN hoặc không có bất kỳ điểm số hợp lệ nào -> UNKNOWN (không ẩn oan)
        if (AI_LABEL_UNKNOWN.equals(aiLabel) || !scores.hasAnyValidScore()) {
            return buildUnknownDecision(
                    input,
                    policy,
                    currentVisibility,
                    currentReview,
                    "AI trả nhãn UNKNOWN hoặc thiếu điểm số hợp lệ; giữ nguyên hiển thị"
            );
        }

        if (input.entityType() == EntityType.DIRECT_MESSAGE) {
            return evaluateDirectMessage(
                    input,
                    policy,
                    currentVisibility,
                    currentReview,
                    effectiveHasMedia,
                    aiLabel,
                    suggestedAction,
                    repeatedHarassment,
                    signals,
                    scores
            );
        }

        return evaluatePostOrComment(
                input,
                policy,
                currentVisibility,
                currentReview,
                effectiveHasMedia,
                aiLabel,
                suggestedAction,
                repeatedHarassment,
                signals,
                scores
        );
    }

    private PolicyDecision evaluatePostOrComment(
            PolicyEvaluationInput input,
            PolicySnapshot policy,
            VisibilityStatus currentVisibility,
            ReviewStatus currentReview,
            boolean hasMedia,
            String aiLabel,
            String suggestedAction,
            boolean repeatedHarassment,
            Set<String> signals,
            ExtractedScores scores
    ) {
        // 1. CRITICAL Visual Safety trên POST có ảnh (>= 0.85): tự xóa mềm HIDDEN + NOT_REQUIRED (không bắt Mod duyệt lại trừ khi Appeal - RULE-A05)
        if (hasMedia && isAtLeast(scores.maxVisualScore(), policy.visualCriticalThreshold())) {
            ReviewStatus targetReview = currentReview == ReviewStatus.APPEALED
                    ? ReviewStatus.APPEALED
                    : ReviewStatus.NOT_REQUIRED;
            boolean queueActive = isQueueActive(targetReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.CRITICAL,
                    VisibilityStatus.HIDDEN,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    true,
                    queueActive,
                    true,
                    "Ảnh bài viết đạt mức CRITICAL Visual Safety (NSFW/bạo lực); tự động ẩn ngay",
                    true
            );
        }

        // 2. CRITICAL văn bản thuần / caption & OCR bài viết (>= 0.90, khi Visual Safety < 0.85): rút tạm HELD_FOR_REVIEW + QUEUED (W_tier = 75)
        boolean ocrCritical = hasMedia && isAtLeast(scores.ocrScore(), policy.criticalThreshold());
        boolean textCritical = isAtLeast(scores.toxicityScore(), policy.criticalThreshold())
                || isAtLeast(scores.captionOrText(), policy.criticalThreshold());
        if (ocrCritical || textCritical) {
            ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.CRITICAL,
                    VisibilityStatus.HELD_FOR_REVIEW,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    true,
                    true,
                    true,
                    ocrCritical
                            ? "Chữ OCR trên ảnh bài viết đạt mức CRITICAL; tạm giữ chờ kiểm duyệt viên xác nhận"
                            : "Nội dung văn bản đạt mức CRITICAL; tạm giữ chờ kiểm duyệt viên xác nhận",
                    ocrCritical
            );
        }

        // 3. HIGH nhánh Ảnh trên POST (Visual Safety 0.70-0.85 HOẶC OCR 0.70-0.90): khung mờ cứng HELD_FOR_REVIEW + QUEUED (W_tier = 60 - RULE-A05)
        boolean visualHigh = hasMedia && isAtLeast(scores.maxVisualScore(), policy.visualHighThreshold());
        boolean ocrHigh = hasMedia && isAtLeast(scores.ocrScore(), policy.highThreshold());
        if (visualHigh || ocrHigh) {
            ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.HIGH,
                    VisibilityStatus.HELD_FOR_REVIEW,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    true,
                    true,
                    true,
                    visualHigh
                            ? "Ảnh bài viết đạt mức HIGH Visual Safety; bật khung mờ cứng HELD_FOR_REVIEW và đẩy ưu tiên kiểm duyệt"
                            : "Chữ OCR trên ảnh bài viết đạt mức HIGH; bật khung mờ cứng HELD_FOR_REVIEW và đẩy ưu tiên kiểm duyệt",
                    true
            );
        }

        // 4. HIGH thuần văn bản (hoặc POST có ảnh sạch nhưng caption/văn bản 0.70-0.90 / repeated harassment): PUBLISHED_FLAGGED + QUEUED
        boolean textHigh = isAtLeast(scores.captionOrText(), policy.highThreshold())
                || isAtLeast(scores.toxicityScore(), policy.highThreshold())
                || repeatedHarassment;
        if (textHigh) {
            ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.HIGH,
                    VisibilityStatus.PUBLISHED_FLAGGED,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    true,
                    true,
                    true,
                    repeatedHarassment
                            ? "Phát hiện nghi ngờ công kích lặp lại (repeated harassment); gắn cờ cảnh báo PUBLISHED_FLAGGED"
                            : "Nội dung văn bản đạt mức HIGH; gắn cờ cảnh báo PUBLISHED_FLAGGED chờ kiểm duyệt",
                    false
            );
        }

        // 5. REVIEW (0.35-0.70 hoặc mâu thuẫn ngữ cảnh / OCR độ tin cậy thấp / ảnh vùng xám / NEEDS_REVIEW / nhãn != CLEAN):
        // đặt PUBLISHED (hạ PUBLISHED_FLAGGED -> PUBLISHED sau sửa bài theo docs/02 Mục 5) + QUEUED
        if (shouldRouteToReview(policy, scores, hasMedia, aiLabel, suggestedAction, signals)) {
            VisibilityStatus targetVisibility = VisibilityStatus.PUBLISHED;
            ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.REVIEW,
                    targetVisibility,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    targetVisibility != currentVisibility,
                    true,
                    false,
                    "Nội dung thuộc mức REVIEW hoặc có tín hiệu ngữ cảnh/OCR/ảnh vùng xám cần kiểm duyệt viên thẩm định",
                    false
            );
        }

        // 6. LOW (< 0.35, không cờ REVIEW/UNKNOWN): PUBLISHED + NOT_REQUIRED (giữ hàng chờ nếu đang có Report/Appeal)
        VisibilityStatus targetVisibility = VisibilityStatus.PUBLISHED;
        ReviewStatus targetReview = input.hasReportOrAppeal()
                ? resolveQueuedReviewStatus(currentReview)
                : ReviewStatus.NOT_REQUIRED;
        boolean queueActive = isQueueActive(targetReview);
        return new PolicyDecision(
                policy.policyVersion(),
                RiskTier.LOW,
                targetVisibility,
                targetReview,
                isAssignableReviewStatus(targetReview),
                targetVisibility != currentVisibility,
                queueActive,
                false,
                input.hasReportOrAppeal()
                        ? "AI đánh giá LOW nhưng thực thể đang có báo cáo/kháng nghị mở; giữ trên hàng chờ kiểm duyệt"
                        : "Nội dung an toàn ở mức LOW",
                false
        );
    }

    private PolicyDecision evaluateDirectMessage(
            PolicyEvaluationInput input,
            PolicySnapshot policy,
            VisibilityStatus currentVisibility,
            ReviewStatus currentReview,
            boolean hasMedia,
            String aiLabel,
            String suggestedAction,
            boolean repeatedHarassment,
            Set<String> signals,
            ExtractedScores scores
    ) {
        // 1. CRITICAL trên DM có ảnh (Visual Safety >= 0.85 HOẶC OCR >= 0.90 HOẶC toxicity_score >= 0.90):
        // tự động xóa mềm HIDDEN + NOT_REQUIRED (Zero-Human-Eyes theo RULE-S07; giữ APPEALED nếu đang kháng nghị)
        boolean dmImageCritical = hasMedia && (
                isAtLeast(scores.maxVisualScore(), policy.visualCriticalThreshold())
                        || isAtLeast(scores.ocrScore(), policy.criticalThreshold())
                        || isAtLeast(scores.toxicityScore(), policy.criticalThreshold())
        );
        if (dmImageCritical) {
            ReviewStatus targetReview = currentReview == ReviewStatus.APPEALED
                    ? ReviewStatus.APPEALED
                    : ReviewStatus.NOT_REQUIRED;
            boolean queueActive = isQueueActive(targetReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.CRITICAL,
                    VisibilityStatus.HIDDEN,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    true,
                    queueActive,
                    true,
                    "Ảnh tin nhắn đạt mức CRITICAL; tự động xóa mềm ngay (Zero-Human-Eyes)",
                    true
            );
        }

        // 2. CRITICAL trên DM thuần văn bản đã có Report/Appeal (toxicity >= 0.90): rút tạm HELD_FOR_REVIEW + QUEUED
        if (!hasMedia && input.hasReportOrAppeal()
                && (isAtLeast(scores.toxicityScore(), policy.criticalThreshold())
                || isAtLeast(scores.captionOrText(), policy.criticalThreshold()))) {
            ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.CRITICAL,
                    VisibilityStatus.HELD_FOR_REVIEW,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    true,
                    true,
                    true,
                    "Tin nhắn bị báo cáo đạt mức CRITICAL; tạm giữ HELD_FOR_REVIEW chờ kiểm duyệt viên xử lý",
                    false
            );
        }

        // 3. HIGH nhánh Ảnh trên DM (Visual Safety 0.70-0.85 HOẶC OCR 0.70-0.90):
        // khung mờ cứng HELD_FOR_REVIEW + QUEUED (Cổng 1 RULE-S07 khi chưa có Report/Appeal: Mod chỉ xem đúng 1 ảnh)
        boolean dmVisualHigh = hasMedia && isAtLeast(scores.maxVisualScore(), policy.visualHighThreshold());
        boolean dmOcrHigh = hasMedia && isAtLeast(scores.ocrScore(), policy.highThreshold());
        if (dmVisualHigh || dmOcrHigh) {
            ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.HIGH,
                    VisibilityStatus.HELD_FOR_REVIEW,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    true,
                    true,
                    true,
                    dmVisualHigh
                            ? "Ảnh tin nhắn đạt mức HIGH Visual Safety; bật khung mờ cứng HELD_FOR_REVIEW và đẩy ưu tiên kiểm duyệt"
                            : "Chữ OCR trên ảnh tin nhắn đạt mức HIGH; bật khung mờ cứng HELD_FOR_REVIEW và đẩy ưu tiên kiểm duyệt",
                    true
            );
        }

        // 4. Chốt cứng RULE-S07 cho ảnh chat tự quét (chưa có Report/Appeal):
        // nếu ảnh không chạm HIGH/CRITICAL thì giữ PUBLISHED + NOT_REQUIRED (Zero-Human-Eyes, không đẩy text DM lên Cổng 1)
        if (!input.hasReportOrAppeal()) {
            boolean imageReview = isAtLeast(scores.maxVisualScore(), policy.lowThreshold())
                    || isAtLeast(scores.ocrScore(), policy.lowThreshold())
                    || isAtLeast(scores.toxicityScore(), policy.lowThreshold())
                    || hasReviewSignal(signals)
                    || SUGGESTED_ACTION_NEEDS_REVIEW.equals(suggestedAction)
                    || (!aiLabel.isEmpty() && !AI_LABEL_CLEAN.equals(aiLabel));
            RiskTier tier = imageReview ? RiskTier.REVIEW : RiskTier.LOW;
            return new PolicyDecision(
                    policy.policyVersion(),
                    tier,
                    VisibilityStatus.PUBLISHED,
                    ReviewStatus.NOT_REQUIRED,
                    false,
                    false,
                    false,
                    false,
                    tier == RiskTier.REVIEW
                            ? "Ảnh tin nhắn tự quét mức REVIEW; giữ PUBLISHED và NOT_REQUIRED theo RULE-S07 (Zero-Human-Eyes)"
                            : "Ảnh tin nhắn tự quét an toàn ở mức LOW; giữ PUBLISHED và NOT_REQUIRED",
                    false
            );
        }

        // 5. Các nhánh còn lại cho DM đã có Report hoặc Appeal (Cổng 2 RULE-S07):
        // KHÔNG dùng PUBLISHED_FLAGGED cho DIRECT_MESSAGE (docs/04 Mục 7.1); luôn giữ/đẩy QUEUED (hoặc APPEALED/UNDER_REVIEW)
        VisibilityStatus preservedDmVisibility = preserveDmVisibilityForReportedContent(currentVisibility);
        ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);

        Double effectiveTextScore = resolveEffectiveTextScore(scores, hasMedia);
        boolean textHigh = isAtLeast(effectiveTextScore, policy.highThreshold())
                || isAtLeast(scores.toxicityScore(), policy.highThreshold())
                || repeatedHarassment;
        if (textHigh) {
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.HIGH,
                    preservedDmVisibility,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    preservedDmVisibility != currentVisibility,
                    true,
                    true,
                    "Tin nhắn bị báo cáo đạt mức HIGH; giữ hiển thị và đẩy ưu tiên hàng chờ kiểm duyệt",
                    false
            );
        }

        if (shouldRouteToReview(policy, scores, hasMedia, aiLabel, suggestedAction, signals)) {
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.REVIEW,
                    preservedDmVisibility,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    preservedDmVisibility != currentVisibility,
                    true,
                    false,
                    "Tin nhắn bị báo cáo thuộc mức REVIEW; giữ trên hàng chờ kiểm duyệt",
                    false
            );
        }

        return new PolicyDecision(
                policy.policyVersion(),
                RiskTier.LOW,
                preservedDmVisibility,
                targetReview,
                isAssignableReviewStatus(targetReview),
                preservedDmVisibility != currentVisibility,
                true,
                false,
                "Tin nhắn bị báo cáo được AI đánh giá LOW; vẫn giữ trên hàng chờ để kiểm duyệt viên đóng báo cáo",
                false
        );
    }

    private PolicyDecision buildUnknownDecision(
            PolicyEvaluationInput input,
            PolicySnapshot policy,
            VisibilityStatus currentVisibility,
            ReviewStatus currentReview,
            String reason
    ) {
        if (input.entityType() == EntityType.DIRECT_MESSAGE) {
            if (!input.hasReportOrAppeal()) {
                // Chốt cứng RULE-S07: ảnh chat tự quét gặp UNKNOWN giữ PUBLISHED + NOT_REQUIRED
                return new PolicyDecision(
                        policy.policyVersion(),
                        RiskTier.UNKNOWN,
                        VisibilityStatus.PUBLISHED,
                        ReviewStatus.NOT_REQUIRED,
                        false,
                        false,
                        false,
                        false,
                        reason + " (ảnh chat tự quét giữ NOT_REQUIRED theo RULE-S07)",
                        false
                );
            }
            VisibilityStatus preservedDmVisibility = preserveDmVisibilityForReportedContent(currentVisibility);
            ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
            return new PolicyDecision(
                    policy.policyVersion(),
                    RiskTier.UNKNOWN,
                    preservedDmVisibility,
                    targetReview,
                    isAssignableReviewStatus(targetReview),
                    preservedDmVisibility != currentVisibility,
                    true,
                    false,
                    reason,
                    false
            );
        }

        VisibilityStatus targetVisibility = currentVisibility == VisibilityStatus.PUBLISHED_FLAGGED
                ? VisibilityStatus.PUBLISHED_FLAGGED
                : VisibilityStatus.PUBLISHED;
        ReviewStatus targetReview = resolveQueuedReviewStatus(currentReview);
        return new PolicyDecision(
                policy.policyVersion(),
                RiskTier.UNKNOWN,
                targetVisibility,
                targetReview,
                isAssignableReviewStatus(targetReview),
                targetVisibility != currentVisibility,
                true,
                false,
                reason,
                false
        );
    }

    private boolean shouldRouteToReview(
            PolicySnapshot policy,
            ExtractedScores scores,
            boolean hasMedia,
            String aiLabel,
            String suggestedAction,
            Set<String> signals
    ) {
        if (isAtLeast(scores.toxicityScore(), policy.lowThreshold())
                || isAtLeast(scores.captionOrText(), policy.lowThreshold())) {
            return true;
        }
        if (hasMedia && (isAtLeast(scores.ocrScore(), policy.lowThreshold())
                || isAtLeast(scores.maxVisualScore(), policy.lowThreshold()))) {
            return true;
        }
        if (SUGGESTED_ACTION_NEEDS_REVIEW.equals(suggestedAction)) {
            return true;
        }
        if (hasReviewSignal(signals)) {
            return true;
        }
        // Bảo vệ nguyên tắc LOW đòi hỏi ai_label = CLEAN (docs/02 Mục 5.1)
        return !aiLabel.isEmpty() && !AI_LABEL_CLEAN.equals(aiLabel);
    }

    private static boolean hasReviewSignal(Set<String> signals) {
        for (String signal : signals) {
            if (REVIEW_TRIGGER_SIGNALS.contains(signal)) {
                return true;
            }
        }
        return false;
    }

    private static ExtractedScores extractScores(AiAdvisoryResponse response, boolean hasMedia) {
        Double toxicityScore = sanitizeScore(response.toxicityScore());
        AiSourceScoresDto sourceScores = response.sourceScores();

        Double captionOrText = sanitizeScore(sourceScores != null ? sourceScores.captionOrText() : null);
        Double ocrScore = hasMedia ? sanitizeScore(sourceScores != null ? sourceScores.ocr() : null) : null;
        Double visualNsfw = hasMedia ? sanitizeScore(sourceScores != null ? sourceScores.visualNsfw() : null) : null;
        Double visualViolence = hasMedia ? sanitizeScore(sourceScores != null ? sourceScores.visualViolence() : null) : null;

        // Quy tắc worst-tier wins trên toàn bộ ảnh đính kèm (1..4 ảnh) trong extracted_media (docs/02 Mục 3)
        if (hasMedia && response.extractedMedia() != null) {
            for (AiExtractedMediaDto media : response.extractedMedia()) {
                if (media == null || media.visualSafety() == null) {
                    continue;
                }
                AiVisualSafetyDto vs = media.visualSafety();
                visualNsfw = maxNonNull(visualNsfw, sanitizeScore(vs.nsfwScore()));
                visualViolence = maxNonNull(visualViolence, sanitizeScore(vs.violenceScore()));
            }
        }

        Double maxVisualScore = maxNonNull(visualNsfw, visualViolence);
        boolean hasAnyValidScore = toxicityScore != null
                || captionOrText != null
                || ocrScore != null
                || maxVisualScore != null;

        return new ExtractedScores(
                toxicityScore,
                captionOrText,
                ocrScore,
                visualNsfw,
                visualViolence,
                maxVisualScore,
                hasAnyValidScore
        );
    }

    private static Double resolveEffectiveTextScore(ExtractedScores scores, boolean hasMedia) {
        if (scores.captionOrText() != null) {
            return scores.captionOrText();
        }
        if (!hasMedia) {
            return scores.toxicityScore();
        }
        // Khi payload bài có ảnh nhưng chưa tách source_scores riêng cho OCR/Visual, fallback về toxicityScore
        if (scores.ocrScore() == null && scores.maxVisualScore() == null) {
            return scores.toxicityScore();
        }
        return null;
    }

    private static ReviewStatus resolveQueuedReviewStatus(ReviewStatus currentReview) {
        if (currentReview == ReviewStatus.UNDER_REVIEW || currentReview == ReviewStatus.APPEALED) {
            return currentReview;
        }
        return ReviewStatus.QUEUED;
    }

    private static boolean isAssignableReviewStatus(ReviewStatus status) {
        return status == ReviewStatus.QUEUED || status == ReviewStatus.APPEALED;
    }

    private static boolean isQueueActive(ReviewStatus status) {
        return status == ReviewStatus.QUEUED
                || status == ReviewStatus.UNDER_REVIEW
                || status == ReviewStatus.APPEALED;
    }

    private static VisibilityStatus preserveDmVisibilityForReportedContent(VisibilityStatus currentVisibility) {
        if (currentVisibility == VisibilityStatus.HELD_FOR_REVIEW || currentVisibility == VisibilityStatus.HIDDEN) {
            return currentVisibility;
        }
        return VisibilityStatus.PUBLISHED;
    }

    private static VisibilityStatus parseVisibilityOrDefault(String raw, VisibilityStatus fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return VisibilityStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private static ReviewStatus parseReviewOrDefault(String raw, ReviewStatus fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return ReviewStatus.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private static String normalizeUpper(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }

    private static Set<String> normalizeSignals(List<String> rawSignals) {
        if (rawSignals == null || rawSignals.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> normalized = new HashSet<>(rawSignals.size());
        for (String signal : rawSignals) {
            if (signal != null && !signal.isBlank()) {
                normalized.add(signal.trim().toLowerCase(Locale.ROOT));
            }
        }
        return normalized;
    }

    private static Double sanitizeScore(Double score) {
        if (score == null || score.isNaN() || score.isInfinite() || score < 0.0 || score > 1.0) {
            return null;
        }
        return score;
    }

    private static Double maxNonNull(Double a, Double b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return Math.max(a, b);
    }

    private static boolean isAtLeast(Double score, double threshold) {
        return score != null && score >= threshold;
    }
}
