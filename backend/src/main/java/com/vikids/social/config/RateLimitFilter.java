package com.vikids.social.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.security.PermissionGuard;
import com.vikids.social.common.GlobalExceptionHandler;
import com.vikids.social.common.HashUtils;
import com.vikids.social.common.enums.Role;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// Chống spam Lớp 1 (Rate Limit phân tầng theo userId + tuổi tài khoản <24h),
// Lớp 2 (chống lặp văn bản SHA-256, miễn đếm chỉ khi Idempotency-Key replay khớp) và Lớp 3 (cooldown:{userId}) (RULE-S06)
@Component
public class RateLimitFilter extends OncePerRequestFilter {

    private static final Pattern POST_WRITE_PATTERN = Pattern.compile("^/api/v1/posts(?:/[^/]+)?$");
    private static final Pattern POST_COMMENT_CREATE_PATTERN = Pattern.compile("^/api/v1/posts/([^/]+)/comments$");
    private static final Pattern COMMENT_PATCH_PATTERN = Pattern.compile("^/api/v1/comments/[^/]+$");
    private static final Pattern MESSAGE_SEND_PATTERN = Pattern.compile("^/api/v1/conversations/[^/]+/messages$");
    private static final Pattern MEMBER_INVITE_PATTERN = Pattern.compile("^/api/v1/(?:conversations|groups)/[^/]+/members$");
    private static final int MAX_INSPECTABLE_BODY_BYTES = 64 * 1024;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 64;

    private record ActionPolicy(
            String actionType,
            int normalLimit,
            int newAccountLimit,
            long windowSeconds,
            boolean publicEndpoint,
            boolean subjectToCooldown,
            boolean checkDuplicateBody,
            String duplicateEntityType
    ) {}

    private record WindowCounter(int count, long resetAtEpochSeconds) {}

    private record ExistingIdempotencyRecord(UUID postId, String body, String requestHash) {}

    private static final class PayloadTooLargeException extends Exception {}

    private final CacheManager cacheManager;
    private final ViKidsProperties properties;
    private final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    public RateLimitFilter(
            CacheManager cacheManager,
            ViKidsProperties properties,
            ObjectMapper objectMapper,
            JdbcTemplate jdbcTemplate
    ) {
        this.cacheManager = cacheManager;
        this.properties = properties;
        this.objectMapper = objectMapper;
        this.jdbcTemplate = jdbcTemplate;
    }

    public void setUserCooldown(UUID userId, Duration duration) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_SPAM_COOLDOWNS);
        if (cache != null && userId != null && duration != null && !duration.isNegative()) {
            long untilEpochSeconds = Instant.now().plus(duration).getEpochSecond();
            cache.put(userId.toString(), untilEpochSeconds);
        }
    }

    public void clearUserCooldown(UUID userId) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_SPAM_COOLDOWNS);
        if (cache != null && userId != null) {
            cache.evict(userId.toString());
        }
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!properties.rateLimit().enabled()) {
            filterChain.doFilter(request, response);
            return;
        }

        ActionPolicy policy = resolvePolicy(request.getMethod(), request.getRequestURI());
        if (policy == null) {
            filterChain.doFilter(request, response);
            return;
        }

        // Chỉ áp dụng nhánh rate limit theo ip: cho endpoint public (login/register)
        if (policy.publicEndpoint()) {
            String ip = request.getRemoteAddr() == null ? "unknown" : request.getRemoteAddr();
            long retryAfter = checkAndIncrementRateLimit(
                    "ip:" + ip,
                    policy.actionType(),
                    policy.normalLimit(),
                    policy.windowSeconds()
            );
            if (retryAfter > 0) {
                writeTooManyRequests(
                        response,
                        "Bạn thao tác quá nhanh. Vui lòng chờ một lát rồi thử lại.",
                        retryAfter
                );
                return;
            }
            filterChain.doFilter(request, response);
            return;
        }

        // Fail-closed 401/403 (RULE-S01): endpoint MXH yêu cầu xác thực chỉ giới hạn vai trò USER,
        // bỏ qua nếu chưa đăng nhập hoặc là MODERATOR/ADMIN để Spring Security / PermissionGuard xử lý
        AuthenticatedUser currentUser = PermissionGuard.currentUserOrNull();
        if (currentUser == null || !Role.USER.name().equals(currentUser.roleCode())) {
            filterChain.doFilter(request, response);
            return;
        }

        // Lớp 3: kiểm tra Strike Cooldown (khóa tạm đăng bài/bình luận/upload ảnh; vẫn cho đọc Feed & nhắn tin văn bản)
        if (policy.subjectToCooldown()) {
            long cooldownRemaining = getCooldownRemainingSeconds(currentUser.userId());
            if (cooldownRemaining > 0) {
                writeTooManyRequests(
                        response,
                        "Tài khoản đang tạm giới hạn đăng bài, bình luận hoặc tải ảnh do vi phạm lặp lại. Vui lòng thử lại sau.",
                        cooldownRemaining
                );
                return;
            }
        }

        // Lớp 1: luôn kiểm tra trước khi đọc/bọc body & Lớp 2, và không miễn giảm theo Idempotency-Key để chống spam DB
        boolean isNewAccount = currentUser.createdAt() != null
                && currentUser.createdAt().isAfter(OffsetDateTime.now(ZoneOffset.UTC).minusHours(24));
        int limit = isNewAccount ? policy.newAccountLimit() : policy.normalLimit();
        long retryAfter = checkAndIncrementRateLimit(
                "u:" + currentUser.userId(),
                policy.actionType(),
                limit,
                policy.windowSeconds()
        );
        if (retryAfter > 0) {
            writeTooManyRequests(
                    response,
                    "Bạn thao tác quá nhanh. Vui lòng chờ một lát rồi thử lại.",
                    retryAfter
            );
            return;
        }

        // Lớp 2: đọc body có trần cứng 64KB chống OOM, sau đó chống lặp văn bản Post/Comment (miễn đếm khi replay hợp lệ)
        HttpServletRequest requestToForward = request;
        if (policy.checkDuplicateBody() && isJsonRequest(request)) {
            byte[] cachedBody;
            try {
                cachedBody = readBoundedBody(request);
            } catch (PayloadTooLargeException ex) {
                writePayloadTooLarge(response);
                return;
            }
            CachedBodyHttpServletRequest wrapped = new CachedBodyHttpServletRequest(request, cachedBody);
            requestToForward = wrapped;

            JsonNode rootNode = parseJsonTree(cachedBody);
            String extractedBody = extractBodyField(rootNode);
            if (extractedBody != null && !extractedBody.isBlank()) {
                boolean validIdempotentReplay = isValidIdempotentReplay(
                        policy.duplicateEntityType(),
                        request,
                        currentUser.userId(),
                        rootNode,
                        extractedBody
                );
                if (!validIdempotentReplay) {
                    long dupRetryAfter = checkAndRecordDuplicate(
                            currentUser.userId(),
                            policy.duplicateEntityType(),
                            extractedBody
                    );
                    if (dupRetryAfter > 0) {
                        writeTooManyRequests(
                                response,
                                "Bạn đang gửi lặp lại cùng một nội dung quá nhiều lần. Vui lòng thử lại sau ít phút.",
                                dupRetryAfter
                        );
                        return;
                    }
                }
            }
        }

        filterChain.doFilter(requestToForward, response);
    }

    private ActionPolicy resolvePolicy(String method, String uri) {
        if ("POST".equalsIgnoreCase(method)) {
            if ("/api/v1/auth/register".equals(uri)) {
                return new ActionPolicy("AUTH_REGISTER", 10, 10, 3600, true, false, false, null);
            }
            if ("/api/v1/auth/login".equals(uri)) {
                return new ActionPolicy("AUTH_LOGIN", 30, 30, 900, true, false, false, null);
            }
            if ("/api/v1/posts".equals(uri)) {
                return new ActionPolicy("POST_WRITE", 5, 2, 600, false, true, true, "POST");
            }
            if (POST_COMMENT_CREATE_PATTERN.matcher(uri).matches()) {
                return new ActionPolicy("COMMENT_WRITE", 15, 5, 60, false, true, true, "COMMENT");
            }
            if ("/api/v1/conversations".equals(uri)) {
                return new ActionPolicy("CONVERSATION_CREATE", 10, 5, 600, false, false, false, null);
            }
            if (MESSAGE_SEND_PATTERN.matcher(uri).matches()) {
                return new ActionPolicy("MESSAGE_SEND", 30, 10, 60, false, false, false, null);
            }
            if ("/api/v1/media/upload".equals(uri)) {
                return new ActionPolicy("MEDIA_UPLOAD", 10, 3, 600, false, true, false, null);
            }
            if ("/api/v1/reports".equals(uri)) {
                return new ActionPolicy("REPORT_CREATE", 10, 10, 3600, false, false, false, null);
            }
            if ("/api/v1/appeals".equals(uri)) {
                return new ActionPolicy("APPEAL_CREATE", 3, 3, 86400, false, false, false, null);
            }
            if (MEMBER_INVITE_PATTERN.matcher(uri).matches()) {
                return new ActionPolicy("MEMBER_INVITE", 10, 5, 600, false, false, false, null);
            }
        } else if ("PATCH".equalsIgnoreCase(method)) {
            if (POST_WRITE_PATTERN.matcher(uri).matches() && !"/api/v1/posts".equals(uri)) {
                return new ActionPolicy("POST_WRITE", 5, 2, 600, false, true, false, null);
            }
            if (COMMENT_PATCH_PATTERN.matcher(uri).matches()) {
                return new ActionPolicy("COMMENT_WRITE", 15, 5, 60, false, true, false, null);
            }
        }
        return null;
    }

    private long getCooldownRemainingSeconds(UUID userId) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_SPAM_COOLDOWNS);
        if (cache == null) {
            return 0L;
        }
        Long untilEpochSeconds = cache.get(userId.toString(), Long.class);
        if (untilEpochSeconds == null) {
            return 0L;
        }
        long remaining = untilEpochSeconds - Instant.now().getEpochSecond();
        return Math.max(0L, remaining);
    }

    @SuppressWarnings("unchecked")
    private long checkAndIncrementRateLimit(String actorKey, String actionType, int limit, long windowSeconds) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_RATE_LIMIT);
        if (cache == null) {
            return 0L;
        }
        String key = actorKey + ":" + actionType;
        long now = Instant.now().getEpochSecond();
        long[] retryAfterHolder = new long[1];

        // Cập nhật nguyên tử trên ConcurrentMap của Caffeine để tránh khóa trên String.intern()
        Object nativeCache = cache.getNativeCache();
        if (nativeCache instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> caffeineCache) {
            ((com.github.benmanes.caffeine.cache.Cache<Object, Object>) caffeineCache).asMap().compute(key, (k, existing) -> {
                WindowCounter current = existing instanceof WindowCounter wc ? wc : null;
                if (current == null || current.resetAtEpochSeconds() <= now) {
                    retryAfterHolder[0] = 0L;
                    return new WindowCounter(1, now + windowSeconds);
                }
                if (current.count() >= limit) {
                    retryAfterHolder[0] = Math.max(1L, current.resetAtEpochSeconds() - now);
                    return current;
                }
                retryAfterHolder[0] = 0L;
                return new WindowCounter(current.count() + 1, current.resetAtEpochSeconds());
            });
            return retryAfterHolder[0];
        }

        WindowCounter current = cache.get(key, WindowCounter.class);
        if (current == null || current.resetAtEpochSeconds() <= now) {
            cache.put(key, new WindowCounter(1, now + windowSeconds));
            return 0L;
        }
        if (current.count() >= limit) {
            return Math.max(1L, current.resetAtEpochSeconds() - now);
        }
        cache.put(key, new WindowCounter(current.count() + 1, current.resetAtEpochSeconds()));
        return 0L;
    }

    @SuppressWarnings("unchecked")
    private long checkAndRecordDuplicate(UUID userId, String entityType, String rawBody) {
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_DUPLICATE_CONTENT);
        if (cache == null) {
            return 0L;
        }
        String normalized = HashUtils.normalizeForDuplicateCheck(rawBody);
        if (normalized.isEmpty()) {
            return 0L;
        }
        String hash = HashUtils.sha256Hex(normalized);
        String key = "dup:" + userId + ":" + entityType + ":" + hash;
        long ttlSeconds = Math.max(5, properties.rateLimit().duplicateTtlMinutes()) * 60L;
        int maxRepeats = Math.max(2, properties.rateLimit().duplicateMaxRepeats());
        long now = Instant.now().getEpochSecond();
        long[] retryAfterHolder = new long[1];

        Object nativeCache = cache.getNativeCache();
        if (nativeCache instanceof com.github.benmanes.caffeine.cache.Cache<?, ?> caffeineCache) {
            ((com.github.benmanes.caffeine.cache.Cache<Object, Object>) caffeineCache).asMap().compute(key, (k, existing) -> {
                WindowCounter current = existing instanceof WindowCounter wc ? wc : null;
                if (current == null || current.resetAtEpochSeconds() <= now) {
                    retryAfterHolder[0] = 0L;
                    return new WindowCounter(1, now + ttlSeconds);
                }
                if (current.count() >= maxRepeats) {
                    retryAfterHolder[0] = Math.max(1L, current.resetAtEpochSeconds() - now);
                    return current;
                }
                int nextCount = current.count() + 1;
                if (nextCount >= maxRepeats) {
                    retryAfterHolder[0] = Math.max(1L, current.resetAtEpochSeconds() - now);
                } else {
                    retryAfterHolder[0] = 0L;
                }
                return new WindowCounter(nextCount, current.resetAtEpochSeconds());
            });
            return retryAfterHolder[0];
        }

        WindowCounter current = cache.get(key, WindowCounter.class);
        if (current == null || current.resetAtEpochSeconds() <= now) {
            cache.put(key, new WindowCounter(1, now + ttlSeconds));
            return 0L;
        }
        int nextCount = current.count() + 1;
        cache.put(key, new WindowCounter(nextCount, current.resetAtEpochSeconds()));
        if (nextCount >= maxRepeats) {
            return Math.max(1L, current.resetAtEpochSeconds() - now);
        }
        return 0L;
    }

    private boolean isValidIdempotentReplay(
            String entityType,
            HttpServletRequest request,
            UUID authorId,
            JsonNode rootNode,
            String extractedBody
    ) {
        String rawKey = request.getHeader("Idempotency-Key");
        if (rawKey == null) {
            return false;
        }
        String createKey = rawKey.trim();
        if (createKey.isEmpty() || createKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            return false;
        }

        String sql = "POST".equals(entityType)
                ? "SELECT NULL::uuid AS post_id, body, request_hash FROM posts WHERE author_id = ? AND create_key = ? LIMIT 1"
                : "SELECT post_id, body, request_hash FROM comments WHERE author_id = ? AND create_key = ? LIMIT 1";

        List<ExistingIdempotencyRecord> rows = jdbcTemplate.query(
                sql,
                (rs, rowNum) -> new ExistingIdempotencyRecord(
                        rs.getObject("post_id", UUID.class),
                        rs.getString("body"),
                        rs.getString("request_hash")
                ),
                authorId,
                createKey
        );
        if (rows.isEmpty()) {
            return false;
        }

        ExistingIdempotencyRecord existing = rows.getFirst();
        if ("COMMENT".equals(entityType)) {
            UUID uriPostId = extractCommentPostId(request.getRequestURI());
            if (uriPostId == null || !uriPostId.equals(existing.postId())) {
                return false;
            }
        }
        if (!Objects.equals(existing.body(), extractedBody)) {
            return false;
        }
        if (existing.requestHash() != null && !existing.requestHash().isBlank()) {
            String canonicalHash = computeCanonicalJsonSha256(rootNode);
            return canonicalHash != null && existing.requestHash().equalsIgnoreCase(canonicalHash);
        }
        return true;
    }

    private UUID extractCommentPostId(String uri) {
        Matcher matcher = POST_COMMENT_CREATE_PATTERN.matcher(uri);
        if (!matcher.matches()) {
            return null;
        }
        try {
            return UUID.fromString(matcher.group(1));
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private String computeCanonicalJsonSha256(JsonNode node) {
        if (node == null) {
            return null;
        }
        try {
            JsonNode canonical = canonicalizeNode(node);
            String canonicalJson = objectMapper.writeValueAsString(canonical);
            return HashUtils.sha256Hex(canonicalJson);
        } catch (IOException ex) {
            return null;
        }
    }

    private JsonNode canonicalizeNode(JsonNode node) {
        if (node.isObject()) {
            ObjectNode sorted = objectMapper.createObjectNode();
            List<String> fieldNames = new ArrayList<>();
            node.fieldNames().forEachRemaining(fieldNames::add);
            Collections.sort(fieldNames);
            for (String fieldName : fieldNames) {
                sorted.set(fieldName, canonicalizeNode(node.get(fieldName)));
            }
            return sorted;
        }
        if (node.isArray()) {
            ArrayNode array = objectMapper.createArrayNode();
            for (JsonNode item : node) {
                array.add(canonicalizeNode(item));
            }
            return array;
        }
        return node;
    }

    private boolean isJsonRequest(HttpServletRequest request) {
        String contentType = request.getContentType();
        return contentType != null && contentType.toLowerCase(Locale.ROOT).contains(MediaType.APPLICATION_JSON_VALUE);
    }

    // Đọc giới hạn tối đa MAX_INSPECTABLE_BODY_BYTES + 1 bytes để chặn Memory DoS / OOM trước khi bọc request
    private static byte[] readBoundedBody(HttpServletRequest request) throws IOException, PayloadTooLargeException {
        long declaredLength = request.getContentLengthLong();
        if (declaredLength > MAX_INSPECTABLE_BODY_BYTES) {
            throw new PayloadTooLargeException();
        }

        int initialCapacity = declaredLength > 0
                ? (int) Math.min(declaredLength, 8192)
                : 4096;
        ByteArrayOutputStream out = new ByteArrayOutputStream(initialCapacity);
        byte[] buffer = new byte[4096];
        int totalRead = 0;
        int maxToRead = MAX_INSPECTABLE_BODY_BYTES + 1;

        ServletInputStream in = request.getInputStream();
        while (totalRead < maxToRead) {
            int remaining = maxToRead - totalRead;
            int bytesRead = in.read(buffer, 0, Math.min(buffer.length, remaining));
            if (bytesRead == -1) {
                break;
            }
            totalRead += bytesRead;
            if (totalRead > MAX_INSPECTABLE_BODY_BYTES) {
                throw new PayloadTooLargeException();
            }
            out.write(buffer, 0, bytesRead);
        }
        return out.toByteArray();
    }

    private JsonNode parseJsonTree(byte[] bodyBytes) {
        if (bodyBytes == null || bodyBytes.length == 0 || bodyBytes.length > MAX_INSPECTABLE_BODY_BYTES) {
            return null;
        }
        try {
            return objectMapper.readTree(bodyBytes);
        } catch (IOException ex) {
            return null;
        }
    }

    private String extractBodyField(JsonNode root) {
        if (root == null || !root.isObject()) {
            return null;
        }
        JsonNode bodyNode = root.get("body");
        return bodyNode != null && bodyNode.isTextual() ? bodyNode.asText() : null;
    }

    private void writeTooManyRequests(HttpServletResponse response, String message, long retryAfterSeconds) throws IOException {
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf(Math.max(1L, retryAfterSeconds)));
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(response.getWriter(), GlobalExceptionHandler.errorBody("TOO_MANY_REQUESTS", message));
    }

    private void writePayloadTooLarge(HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        objectMapper.writeValue(
                response.getWriter(),
                GlobalExceptionHandler.errorBody(
                        "PAYLOAD_TOO_LARGE",
                        "Nội dung yêu cầu vượt quá giới hạn cho phép (tối đa 64KB)."
                )
        );
    }

    private static final class CachedBodyHttpServletRequest extends HttpServletRequestWrapper {

        private final byte[] cachedBody;

        CachedBodyHttpServletRequest(HttpServletRequest request, byte[] cachedBody) {
            super(request);
            this.cachedBody = cachedBody;
        }

        @Override
        public int getContentLength() {
            return cachedBody.length;
        }

        @Override
        public long getContentLengthLong() {
            return cachedBody.length;
        }

        @Override
        public ServletInputStream getInputStream() {
            ByteArrayInputStream bais = new ByteArrayInputStream(cachedBody);
            return new ServletInputStream() {
                @Override
                public boolean isFinished() {
                    return bais.available() == 0;
                }

                @Override
                public boolean isReady() {
                    return true;
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                }

                @Override
                public int read() {
                    return bais.read();
                }

                @Override
                public int read(byte[] b, int off, int len) {
                    return bais.read(b, off, len);
                }
            };
        }

        @Override
        public BufferedReader getReader() {
            return new BufferedReader(new InputStreamReader(getInputStream(), StandardCharsets.UTF_8));
        }
    }
}
