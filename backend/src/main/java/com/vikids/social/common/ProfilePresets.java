package com.vikids.social.common;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

// Whitelist tĩnh an toàn cho avatar, cover, group avatar và sở thích (không nhận URL ngoài, không lưu media_files - RULE-S05/S06)
public final class ProfilePresets {

    public static final int MAX_INTERESTS = 5;

    public static final List<String> AVATARS = List.of(
            "/presets/avatars/cat-blue.png",
            "/presets/avatars/fox-orange.png",
            "/presets/avatars/panda-mint.png",
            "/presets/avatars/rabbit-pink.png",
            "/presets/avatars/owl-purple.png",
            "/presets/avatars/bear-yellow.png"
    );

    public static final List<String> COVERS = List.of(
            "/presets/covers/sky-pastel.png",
            "/presets/covers/forest-mint.png",
            "/presets/covers/sunset-peach.png",
            "/presets/covers/space-indigo.png"
    );

    public static final List<String> GROUP_AVATARS = List.of(
            "/presets/groups/art-palette.png",
            "/presets/groups/book-club.png",
            "/presets/groups/science-lab.png",
            "/presets/groups/sports-star.png",
            "/presets/groups/music-note.png",
            "/presets/groups/nature-leaf.png"
    );

    public static final List<String> INTERESTS = List.of(
            "DRAWING",
            "READING",
            "SCIENCE",
            "SPORTS",
            "MUSIC",
            "CODING",
            "NATURE",
            "COOKING"
    );

    private static final Set<String> AVATAR_SET = Set.copyOf(AVATARS);
    private static final Set<String> COVER_SET = Set.copyOf(COVERS);
    private static final Set<String> GROUP_AVATAR_SET = Set.copyOf(GROUP_AVATARS);
    private static final Set<String> INTEREST_SET = Set.copyOf(INTERESTS);

    // Danh sách thu hẹp từ chửi thề thô tục nặng tuyệt đối (có dấu rõ nghĩa / tiếng Anh thô tục,
    // loại bỏ từ không dấu trùng từ tiếng Việt lành mạnh như lon/cac/buoi/deo - RULE-S06)
    private static final List<String> FORBIDDEN_TERMS = List.of(
            "địt", "đụ", "lồn", "cặc", "buồi", "đéo", "đmm", "đcm", "đkm", "đm", "vkl", "vcl", "vl",
            "dit", "dmm", "dcm", "dkm", "fuck", "fucker", "bitch", "shit",
            "cunt", "dick", "pussy", "porn", "sex"
    );

    private static final Pattern FORBIDDEN_PATTERN = Pattern.compile(
            "(?iu)(?<![\\p{L}\\p{N}_])(" + String.join("|", FORBIDDEN_TERMS) + ")(?![\\p{L}\\p{N}_])"
    );

    private ProfilePresets() {}

    public static boolean isValidAvatar(String avatarUrl) {
        return avatarUrl != null && AVATAR_SET.contains(avatarUrl);
    }

    public static boolean isValidCover(String coverUrl) {
        return coverUrl != null && COVER_SET.contains(coverUrl);
    }

    public static boolean isValidGroupAvatar(String groupAvatarUrl) {
        return groupAvatarUrl != null && GROUP_AVATAR_SET.contains(groupAvatarUrl);
    }

    public static boolean isValidInterest(String interest) {
        return interest != null && INTEREST_SET.contains(interest);
    }

    public static boolean containsForbiddenTerms(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String normalized = Normalizer.normalize(text, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
        return FORBIDDEN_PATTERN.matcher(normalized).find();
    }
}
