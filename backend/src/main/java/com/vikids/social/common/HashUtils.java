package com.vikids.social.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

public final class HashUtils {

    private static final Pattern MULTI_WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern REPEATED_CHAR = Pattern.compile("(.)\\1{2,}", Pattern.UNICODE_CHARACTER_CLASS);

    private HashUtils() {}

    public static String sha256Hex(String input) {
        return sha256Hex(input.getBytes(StandardCharsets.UTF_8));
    }

    public static String sha256Hex(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm not available", ex);
        }
    }

    // Băm SHA-256 JSON chuẩn hóa (sắp xếp đệ quy key theo thứ tự từ điển, giữ thứ tự mảng) dùng chung giữa RateLimitFilter & Idempotency (RULE-S06)
    public static String canonicalJsonSha256(JsonNode node, ObjectMapper objectMapper) {
        if (node == null || objectMapper == null) {
            return null;
        }
        try {
            JsonNode canonical = canonicalizeNode(node, objectMapper);
            String canonicalJson = objectMapper.writeValueAsString(canonical);
            return sha256Hex(canonicalJson);
        } catch (IOException ex) {
            return null;
        }
    }

    private static JsonNode canonicalizeNode(JsonNode node, ObjectMapper objectMapper) {
        if (node.isObject()) {
            ObjectNode sorted = objectMapper.createObjectNode();
            List<String> fieldNames = new ArrayList<>();
            node.fieldNames().forEachRemaining(fieldNames::add);
            Collections.sort(fieldNames);
            for (String fieldName : fieldNames) {
                sorted.set(fieldName, canonicalizeNode(node.get(fieldName), objectMapper));
            }
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode array = objectMapper.createArrayNode();
            for (JsonNode item : node) {
                array.add(canonicalizeNode(item, objectMapper));
            }
            return array;
        }
        return node;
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
