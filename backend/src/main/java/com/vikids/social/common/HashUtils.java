package com.vikids.social.common;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

public final class HashUtils {

    private static final Pattern MULTI_WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern REPEATED_CHAR = Pattern.compile("(.)\\1{2,}", Pattern.UNICODE_CHARACTER_CLASS);

    private HashUtils() {}

    public static String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }

    // Chuẩn hóa văn bản (chữ thường, gộp khoảng trắng, rút gọn ký tự kéo dài) cho Lớp 2 chống spam lặp (RULE-S06)
    public static String normalizeForDuplicateCheck(String text) {
        if (text == null) {
            return "";
        }
        String lower = text.trim().toLowerCase(Locale.ROOT);
        String collapsedSpaces = MULTI_WHITESPACE.matcher(lower).replaceAll(" ");
        return REPEATED_CHAR.matcher(collapsedSpaces).replaceAll("$1$1");
    }
}
