package com.vikids.social.common;

import com.vikids.social.config.ViKidsProperties;
import org.springframework.stereotype.Component;

import java.text.Normalizer;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

// Che nhanh từ chửi thề thô tục nặng tuyệt đối thành *** CHỈ ở tầng dựng DTO cho USER/GUEST (RULE-A06).
// Tuyệt đối không ghi đè *** vào PostgreSQL, không áp dụng cho AI Service, MODERATOR hay ADMIN.
@Component
public class ProfanityMasker {

    private static final String MASK = "***";

    // Danh sách thu hẹp 29 từ/cụm chửi thề thô tục nặng tuyệt đối (có dấu rõ ràng hoặc viết tắt tục tĩu chuyên biệt).
    // Tuyệt đối KHÔNG đưa từ đa nghĩa hoặc từ không dấu trùng nghĩa thường (chó, điên, chết, ngu, lon, buổi, dài...).
    private static final List<String> SEVERE_PROFANITIES = List.of(
            "địt mẹ",
            "đụ má",
            "địt",
            "đụ",
            "lồn",
            "cặc",
            "buồi",
            "đéo",
            "đếch",
            "đcmm",
            "đcm",
            "đmm",
            "đm",
            "dkmm",
            "dkm",
            "dcmm",
            "dcm",
            "dmm",
            "vcl",
            "vkl",
            "vcc",
            "clmm",
            "clgt",
            "cmm",
            "cmn",
            "motherfucker",
            "fucking",
            "fuck",
            "bitch"
    );

    // Dùng Unicode lookbehind/lookahead làm word boundary chính xác cho tiếng Việt có dấu (tránh lỗi \b ASCII)
    private static final Pattern PROFANITY_PATTERN = Pattern.compile(
            "(?<![\\p{L}\\p{N}_])(?:"
                    + SEVERE_PROFANITIES.stream()
                            .sorted(Comparator.comparingInt(String::length).reversed())
                            .map(Pattern::quote)
                            .collect(Collectors.joining("|"))
                    + ")(?![\\p{L}\\p{N}_])",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE
    );

    private final ViKidsProperties properties;

    public ProfanityMasker(ViKidsProperties properties) {
        this.properties = properties;
    }

    public boolean isEnabled() {
        return properties != null
                && properties.profanityMask() != null
                && properties.profanityMask().enabled();
    }

    public String mask(String rawText) {
        if (rawText == null || rawText.isEmpty() || !isEnabled()) {
            return rawText;
        }
        // Chuẩn hóa Unicode NFC trước khi match regex để không lọt tiếng Việt gõ theo tổ hợp NFD (macOS/iOS); chỉ áp dụng trên DTO, không sửa DB
        String normalized = Normalizer.isNormalized(rawText, Normalizer.Form.NFC)
                ? rawText
                : Normalizer.normalize(rawText, Normalizer.Form.NFC);
        return PROFANITY_PATTERN.matcher(normalized).replaceAll(MASK);
    }
}
