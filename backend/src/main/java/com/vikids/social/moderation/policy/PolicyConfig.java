package com.vikids.social.moderation.policy;

import com.vikids.social.common.enums.RiskTier;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

// Tham số chính sách kiểm duyệt Policy Engine (mặc định policy_version = "v1.0")
// Lưu bằng snapshot bất biến trong AtomicReference để Admin đọc/cập nhật an toàn đa luồng ở Chặng 5 (P5-04)
@Component
public class PolicyConfig {

    public static final String DEFAULT_POLICY_VERSION = "v1.0";

    // Ngưỡng văn bản & OCR mặc định (docs/02 Mục 5.1)
    public static final double DEFAULT_LOW_THRESHOLD = 0.35;
    public static final double DEFAULT_HIGH_THRESHOLD = 0.70;
    public static final double DEFAULT_CRITICAL_THRESHOLD = 0.90;

    // Ngưỡng Visual Safety (NSFW / Violence) mặc định (docs/02 Mục 3 & 5.1)
    public static final double DEFAULT_VISUAL_HIGH_THRESHOLD = 0.70;
    public static final double DEFAULT_VISUAL_CRITICAL_THRESHOLD = 0.85;

    // Trọng số nền W_tier và hệ số priority_score mặc định (docs/02 Mục 5.2)
    public static final double DEFAULT_CRITICAL_TIER_WEIGHT = 75.0;
    public static final double DEFAULT_APPEALED_TIER_WEIGHT = 70.0;
    public static final double DEFAULT_HIGH_TIER_WEIGHT = 60.0;
    public static final double DEFAULT_REVIEW_TIER_WEIGHT = 25.0;
    public static final double DEFAULT_USER_REPORTED_TIER_WEIGHT = 25.0;
    public static final double DEFAULT_GROUP_REPORTED_TIER_WEIGHT = 25.0;
    public static final double DEFAULT_UNKNOWN_TIER_WEIGHT = 15.0;
    public static final double DEFAULT_REPORT_UNIT_WEIGHT = 25.0;
    public static final double DEFAULT_MAX_REPORT_SCORE = 100.0;
    public static final double DEFAULT_VIEW_LOG_WEIGHT = 10.0;
    public static final double DEFAULT_AGE_PER_MINUTE = 0.2;
    public static final double DEFAULT_MAX_AGE_SCORE = 20.0;

    // Tham số Chống spam Lớp 3–5 mặc định (docs/02 Mục 5.3 / RULE-S06)
    public static final int DEFAULT_STRIKE_SHORT_WINDOW_MINUTES = 30;
    public static final int DEFAULT_STRIKE_SHORT_THRESHOLD = 3;
    public static final int DEFAULT_COOLDOWN_SHORT_MINUTES = 15;
    public static final int DEFAULT_STRIKE_LONG_WINDOW_HOURS = 24;
    public static final int DEFAULT_STRIKE_LONG_THRESHOLD = 5;
    public static final int DEFAULT_COOLDOWN_LONG_MINUTES = 120;
    public static final int DEFAULT_SPAM_QUEUE_AGGREGATION_THRESHOLD = 5;
    public static final int DEFAULT_FALSE_REPORT_THRESHOLD = 5;
    public static final int DEFAULT_MIN_REPORTER_ACCOUNT_AGE_HOURS = 24;

    public record PolicySnapshot(
            String policyVersion,
            double lowThreshold,
            double highThreshold,
            double criticalThreshold,
            double visualHighThreshold,
            double visualCriticalThreshold,
            double criticalTierWeight,
            double appealedTierWeight,
            double highTierWeight,
            double reviewTierWeight,
            double userReportedTierWeight,
            double groupReportedTierWeight,
            double unknownTierWeight,
            double reportUnitWeight,
            double maxReportScore,
            double viewLogWeight,
            double agePerMinute,
            double maxAgeScore,
            int strikeShortWindowMinutes,
            int strikeShortThreshold,
            int cooldownShortMinutes,
            int strikeLongWindowHours,
            int strikeLongThreshold,
            int cooldownLongMinutes,
            int spamQueueAggregationThreshold,
            int falseReportThreshold,
            int minReporterAccountAgeHours
    ) {
        public PolicySnapshot {
            if (policyVersion == null || policyVersion.isBlank()) {
                throw new IllegalArgumentException("policyVersion không được để trống");
            }
            if (!(lowThreshold > 0.0 && lowThreshold < highThreshold && highThreshold < criticalThreshold && criticalThreshold <= 1.0)) {
                throw new IllegalArgumentException("Ngưỡng văn bản/OCR phải thỏa 0 < lowThreshold < highThreshold < criticalThreshold <= 1");
            }
            if (!(lowThreshold < visualHighThreshold && visualHighThreshold < visualCriticalThreshold && visualCriticalThreshold <= 1.0)) {
                throw new IllegalArgumentException("Ngưỡng Visual Safety phải thỏa lowThreshold < visualHighThreshold < visualCriticalThreshold <= 1");
            }
            if (criticalTierWeight < 0 || appealedTierWeight < 0 || highTierWeight < 0
                    || reviewTierWeight < 0 || userReportedTierWeight < 0 || groupReportedTierWeight < 0
                    || unknownTierWeight < 0 || reportUnitWeight < 0 || maxReportScore < 0
                    || viewLogWeight < 0 || agePerMinute < 0 || maxAgeScore < 0) {
                throw new IllegalArgumentException("Trọng số priority_score không được âm");
            }
            if (strikeShortWindowMinutes <= 0 || strikeShortThreshold <= 0 || cooldownShortMinutes <= 0
                    || strikeLongWindowHours <= 0 || strikeLongThreshold <= 0 || cooldownLongMinutes <= 0
                    || spamQueueAggregationThreshold <= 0 || falseReportThreshold <= 0
                    || minReporterAccountAgeHours < 0) {
                throw new IllegalArgumentException("Tham số chống spam Lớp 3–5 không hợp lệ");
            }
        }

        public static PolicySnapshot defaultV1() {
            return new PolicySnapshot(
                    DEFAULT_POLICY_VERSION,
                    DEFAULT_LOW_THRESHOLD,
                    DEFAULT_HIGH_THRESHOLD,
                    DEFAULT_CRITICAL_THRESHOLD,
                    DEFAULT_VISUAL_HIGH_THRESHOLD,
                    DEFAULT_VISUAL_CRITICAL_THRESHOLD,
                    DEFAULT_CRITICAL_TIER_WEIGHT,
                    DEFAULT_APPEALED_TIER_WEIGHT,
                    DEFAULT_HIGH_TIER_WEIGHT,
                    DEFAULT_REVIEW_TIER_WEIGHT,
                    DEFAULT_USER_REPORTED_TIER_WEIGHT,
                    DEFAULT_GROUP_REPORTED_TIER_WEIGHT,
                    DEFAULT_UNKNOWN_TIER_WEIGHT,
                    DEFAULT_REPORT_UNIT_WEIGHT,
                    DEFAULT_MAX_REPORT_SCORE,
                    DEFAULT_VIEW_LOG_WEIGHT,
                    DEFAULT_AGE_PER_MINUTE,
                    DEFAULT_MAX_AGE_SCORE,
                    DEFAULT_STRIKE_SHORT_WINDOW_MINUTES,
                    DEFAULT_STRIKE_SHORT_THRESHOLD,
                    DEFAULT_COOLDOWN_SHORT_MINUTES,
                    DEFAULT_STRIKE_LONG_WINDOW_HOURS,
                    DEFAULT_STRIKE_LONG_THRESHOLD,
                    DEFAULT_COOLDOWN_LONG_MINUTES,
                    DEFAULT_SPAM_QUEUE_AGGREGATION_THRESHOLD,
                    DEFAULT_FALSE_REPORT_THRESHOLD,
                    DEFAULT_MIN_REPORTER_ACCOUNT_AGE_HOURS
            );
        }

        public double tierWeight(RiskTier tier) {
            if (tier == null) {
                return unknownTierWeight;
            }
            return switch (tier) {
                case CRITICAL -> criticalTierWeight;
                case HIGH -> highTierWeight;
                case REVIEW -> reviewTierWeight;
                case UNKNOWN -> unknownTierWeight;
                case LOW -> 0.0;
            };
        }
    }

    private final AtomicReference<PolicySnapshot> activePolicy;

    public PolicyConfig() {
        this.activePolicy = new AtomicReference<>(PolicySnapshot.defaultV1());
    }

    private PolicyConfig(PolicySnapshot snapshot) {
        this.activePolicy = new AtomicReference<>(Objects.requireNonNull(snapshot, "snapshot không được null"));
    }

    public static PolicyConfig withSnapshot(PolicySnapshot snapshot) {
        return new PolicyConfig(snapshot);
    }

    public PolicySnapshot getActivePolicy() {
        return activePolicy.get();
    }

    public void updateActivePolicy(PolicySnapshot updated) {
        this.activePolicy.set(Objects.requireNonNull(updated, "updated policy không được null"));
    }

    public String getPolicyVersion() {
        return activePolicy.get().policyVersion();
    }

    public double getLowThreshold() {
        return activePolicy.get().lowThreshold();
    }

    public double getHighThreshold() {
        return activePolicy.get().highThreshold();
    }

    public double getCriticalThreshold() {
        return activePolicy.get().criticalThreshold();
    }

    public double getVisualHighThreshold() {
        return activePolicy.get().visualHighThreshold();
    }

    public double getVisualCriticalThreshold() {
        return activePolicy.get().visualCriticalThreshold();
    }

    public double getTierWeight(RiskTier tier) {
        return activePolicy.get().tierWeight(tier);
    }

    public double getAppealedTierWeight() {
        return activePolicy.get().appealedTierWeight();
    }

    public double getUserReportedTierWeight() {
        return activePolicy.get().userReportedTierWeight();
    }

    public double getGroupReportedTierWeight() {
        return activePolicy.get().groupReportedTierWeight();
    }

    public double getReportUnitWeight() {
        return activePolicy.get().reportUnitWeight();
    }

    public double getMaxReportScore() {
        return activePolicy.get().maxReportScore();
    }

    public double getViewLogWeight() {
        return activePolicy.get().viewLogWeight();
    }

    public double getAgePerMinute() {
        return activePolicy.get().agePerMinute();
    }

    public double getMaxAgeScore() {
        return activePolicy.get().maxAgeScore();
    }

    public int getStrikeShortWindowMinutes() {
        return activePolicy.get().strikeShortWindowMinutes();
    }

    public int getStrikeShortThreshold() {
        return activePolicy.get().strikeShortThreshold();
    }

    public int getCooldownShortMinutes() {
        return activePolicy.get().cooldownShortMinutes();
    }

    public int getStrikeLongWindowHours() {
        return activePolicy.get().strikeLongWindowHours();
    }

    public int getStrikeLongThreshold() {
        return activePolicy.get().strikeLongThreshold();
    }

    public int getCooldownLongMinutes() {
        return activePolicy.get().cooldownLongMinutes();
    }

    public int getSpamQueueAggregationThreshold() {
        return activePolicy.get().spamQueueAggregationThreshold();
    }

    public int getFalseReportThreshold() {
        return activePolicy.get().falseReportThreshold();
    }

    public int getMinReporterAccountAgeHours() {
        return activePolicy.get().minReporterAccountAgeHours();
    }
}
