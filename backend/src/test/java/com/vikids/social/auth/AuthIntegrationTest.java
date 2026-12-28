package com.vikids.social.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.auth.security.JwtTokenProvider;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.common.HashUtils;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.config.RateLimitFilter;
import com.vikids.social.user.ProfileEntity;
import com.vikids.social.user.ProfileRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class AuthIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private UserRoleRepository userRoleRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtTokenProvider jwtTokenProvider;

    @Autowired
    private RbacPermissionService rbacPermissionService;

    @Autowired
    private RateLimitFilter rateLimitFilter;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void cleanState() {
        jdbcTemplate.execute("DELETE FROM audit_logs");
        jdbcTemplate.execute("DELETE FROM moderation_claims");
        jdbcTemplate.execute("DELETE FROM ai_analyses");
        jdbcTemplate.execute("DELETE FROM moderation_jobs");
        jdbcTemplate.execute("DELETE FROM post_likes");
        jdbcTemplate.execute("DELETE FROM comment_likes");
        jdbcTemplate.execute("DELETE FROM comments");
        jdbcTemplate.execute("DELETE FROM direct_messages");
        jdbcTemplate.execute("DELETE FROM conversation_participants");
        jdbcTemplate.execute("DELETE FROM conversations");
        jdbcTemplate.execute("DELETE FROM media_files");
        jdbcTemplate.execute("DELETE FROM posts");
        jdbcTemplate.execute("DELETE FROM group_members");
        jdbcTemplate.execute("DELETE FROM groups");
        jdbcTemplate.execute("DELETE FROM friendships");
        jdbcTemplate.execute("DELETE FROM user_roles");
        jdbcTemplate.execute("DELETE FROM profiles");
        jdbcTemplate.execute("DELETE FROM users");
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    @Test
    void registerCreatesUserProfileAndUserRoleAndRejectsDuplicates() throws Exception {
        Map<String, Object> body = Map.of(
                "username", "an_minh",
                "email", "an@vikids.local",
                "password", "Password123!",
                "displayName", "Nguyễn Minh An"
        );

        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("X-Request-Id"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Referrer-Policy", "strict-origin-when-cross-origin"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.tokenType").value("Bearer"))
                .andExpect(jsonPath("$.user.username").value("an_minh"))
                .andExpect(jsonPath("$.user.displayName").value("Nguyễn Minh An"))
                .andExpect(jsonPath("$.user.role").value("USER"))
                .andExpect(jsonPath("$.user.status").value("ACTIVE"))
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        UUID userId = UUID.fromString(json.get("user").get("id").asText());
        assertThat(profileRepository.findById(userId)).isPresent();
        assertThat(userRoleRepository.findRoleCodesByUserId(userId)).containsExactly("USER");

        // Trùng username hoặc email trả 409 CONFLICT
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));
    }

    @Test
    void loginPreventsUserEnumerationAndLocksOutAfterFiveFailuresPerIdentifierAndIp() throws Exception {
        seedAccount("user1", "user1@vikids.local", "User1234!", "Bé An", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(2));

        // Sai username và sai mật khẩu đều trả cùng 1 thông báo lỗi chung (chống User Enumeration)
        MvcResult wrongUserRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.1");
                            return req;
                        })
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", "khong_ton_tai",
                                "password", "WrongPass!"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andReturn();

        MvcResult wrongPassRes = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.2");
                            return req;
                        })
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", "user1",
                                "password", "WrongPass!"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andReturn();

        String msg1 = objectMapper.readTree(wrongUserRes.getResponse().getContentAsString()).get("message").asText();
        String msg2 = objectMapper.readTree(wrongPassRes.getResponse().getContentAsString()).get("message").asText();
        assertThat(msg1).isEqualTo(msg2);

        // Thử sai thêm 4 lần nữa (tổng 5 lần) tại cùng IP 10.0.0.2 -> lần thứ 6 bị khóa tạm 429 + Retry-After
        for (int i = 0; i < 4; i++) {
            mockMvc.perform(post("/api/v1/auth/login")
                            .contentType(MediaType.APPLICATION_JSON)
                            .with(req -> {
                                req.setRemoteAddr("10.0.0.2");
                                return req;
                            })
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "usernameOrEmail", "user1",
                                    "password", "WrongPass!"
                            ))))
                    .andExpect(status().isUnauthorized());
        }

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.2");
                            return req;
                        })
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", "user1",
                                "password", "User1234!"
                        ))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));

        // Cùng user ở IP khác không bị khóa chéo (chống DoS khóa nick admin/mod)
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.99");
                            return req;
                        })
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", "user1@vikids.local",
                                "password", "User1234!"
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty());
    }

    @Test
    void logoutChangePasswordAndSuspendedStatusRevokeJwtImmediately() throws Exception {
        UserEntity user = seedAccount("user2", "user2@vikids.local", "User1234!", "Bé Bình", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(2));
        String token1 = loginAndGetToken("user2", "User1234!");

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("user2@vikids.local"));

        // Logout -> token cũ bị blacklist ngay lập tức
        mockMvc.perform(post("/api/v1/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer " + token1))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token1))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // Đổi mật khẩu: sai mật khẩu cũ trả 400; đúng mật khẩu cũ thu hồi JWT cũ và đăng nhập bằng mật khẩu mới OK
        String token2 = loginAndGetToken("user2", "User1234!");
        mockMvc.perform(patch("/api/v1/auth/password")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "WrongOld!",
                                "newPassword", "NewPass123!"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(patch("/api/v1/auth/password")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token2)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "User1234!",
                                "newPassword", "NewPass123!"
                        ))))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token2))
                .andExpect(status().isUnauthorized());

        String token3 = loginAndGetToken("user2", "NewPass123!");
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token3))
                .andExpect(status().isOk());

        // Tài khoản bị SUSPENDED + evict cache -> JWT cũ lập tức mất hiệu lực (401)
        user.setStatus("SUSPENDED");
        userRepository.save(user);
        rbacPermissionService.evictUserAuthState(user.getId());

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token3))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void strictRoleSeparationAndActuatorBoundariesAreEnforcedFailClosed() throws Exception {
        seedAccount("user1", "user1@vikids.local", "User1234!", "Bé An", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(2));
        seedAccount("mod1", "mod1@vikids.local", "Mod12345!", "Kiểm duyệt 1", "MODERATOR", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(2));
        seedAccount("admin", "admin@vikids.local", "Admin123!", "Quản trị viên", "ADMIN", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(2));

        String userToken = loginAndGetToken("user1", "User1234!");
        String modToken = loginAndGetToken("mod1", "Mod12345!");
        String adminToken = loginAndGetToken("admin", "Admin123!");

        // MODERATOR và ADMIN gọi API MXH (PROFILE:UPDATE, PROFILE:READ, xem hồ sơ công khai) -> 403 FORBIDDEN
        for (String staffToken : List.of(modToken, adminToken)) {
            mockMvc.perform(patch("/api/v1/users/me")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"bio\":\"hello\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));

            mockMvc.perform(get("/api/v1/users/search?q=user")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));

            mockMvc.perform(get("/api/v1/users/user1")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));
        }

        // /actuator/health mở Public; /actuator/metrics chỉ mở cho ADMIN
        mockMvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mockMvc.perform(get("/actuator/metrics")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/actuator/metrics").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator/metrics").header(HttpHeaders.AUTHORIZATION, "Bearer " + modToken))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/actuator/metrics").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    void presetsAndProfilePartialUpdateValidationWorkCorrectly() throws Exception {
        seedAccount("user1", "user1@vikids.local", "User1234!", "Bé An", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(2));
        String token = loginAndGetToken("user1", "User1234!");

        mockMvc.perform(get("/api/v1/presets"))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, "max-age=3600, public"))
                .andExpect(jsonPath("$.avatars").isArray())
                .andExpect(jsonPath("$.covers").isArray())
                .andExpect(jsonPath("$.groupAvatars").isArray())
                .andExpect(jsonPath("$.interests", hasItem("CODING")));

        // Cập nhật hợp lệ
        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "displayName", "Minh An",
                                "bio", "Mình thích vẽ tranh và đọc sách.",
                                "avatarUrl", ProfilePresets.AVATARS.getFirst(),
                                "coverUrl", ProfilePresets.COVERS.getFirst(),
                                "gradeLevel", "PRIMARY",
                                "gender", "FEMALE",
                                "interests", List.of("DRAWING", "READING", "SCIENCE")
                        ))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Minh An"))
                .andExpect(jsonPath("$.gradeLevel").value("PRIMARY"))
                .andExpect(jsonPath("$.gender").value("FEMALE"))
                .andExpect(jsonPath("$.interests", containsInAnyOrder("DRAWING", "READING", "SCIENCE")));

        // Partial update: không gửi displayName -> giữ nguyên; gửi bio = null -> xóa bio
        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\": null, \"gradeLevel\": \"SECONDARY\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Minh An"))
                .andExpect(jsonPath("$.bio").value(nullValue()))
                .andExpect(jsonPath("$.gradeLevel").value("SECONDARY"));

        // Từ chối URL ngoài whitelist cho avatarUrl & coverUrl
        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"avatarUrl\":\"https://evil.example.com/a.png\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // Từ chối > 5 thẻ interests hoặc mã lạ
        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "interests", List.of("DRAWING", "READING", "SCIENCE", "SPORTS", "MUSIC", "CODING")
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"interests\":[\"CUSTOM_TAG\"]}"))
                .andExpect(status().isBadRequest());

        // Từ chối từ cấm trong bio / displayName
        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":\"nói bậy vcl luôn\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void searchUsersAndPublicProfileRespectRoleSuspendedAndTwoWayBlock() throws Exception {
        OffsetDateTime oldDate = OffsetDateTime.now(ZoneOffset.UTC).minusDays(3);
        UserEntity viewer = seedAccount("viewer_an", "viewer@vikids.local", "User1234!", "An Viewer", "USER", "ACTIVE", oldDate);
        UserEntity friend = seedAccount("friend_lan", "lan@vikids.local", "User1234!", "Lan Bạn Thân", "USER", "ACTIVE", oldDate);
        UserEntity pendingOut = seedAccount("pending_out", "pout@vikids.local", "User1234!", "Minh Chờ Duyệt", "USER", "ACTIVE", oldDate);
        UserEntity pendingIn = seedAccount("pending_in", "pin@vikids.local", "User1234!", "Hòa Gửi Lời Mời", "USER", "ACTIVE", oldDate);
        UserEntity blocked = seedAccount("blocked_user", "blk@vikids.local", "User1234!", "Người Bị Chặn", "USER", "ACTIVE", oldDate);
        seedAccount("suspended_user", "sus@vikids.local", "User1234!", "Lan Suspended", "USER", "SUSPENDED", oldDate);
        seedAccount("mod_lan", "modlan@vikids.local", "Mod12345!", "Lan Moderator", "MODERATOR", "ACTIVE", oldDate);

        insertFriendship(viewer.getId(), friend.getId(), viewer.getId(), "ACCEPTED");
        insertFriendship(viewer.getId(), pendingOut.getId(), viewer.getId(), "PENDING");
        insertFriendship(viewer.getId(), pendingIn.getId(), pendingIn.getId(), "PENDING");
        insertFriendship(viewer.getId(), blocked.getId(), blocked.getId(), "BLOCKED");

        String viewerToken = loginAndGetToken("viewer_an", "User1234!");

        // Tìm kiếm chỉ trả USER đang ACTIVE và loại trừ MODERATOR, SUSPENDED, BLOCKED 2 chiều
        mockMvc.perform(get("/api/v1/users/search?q=Lan&page=1&size=20")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].username").value("friend_lan"))
                .andExpect(jsonPath("$.items[0].displayName").value("Lan Bạn Thân"));

        mockMvc.perform(get("/api/v1/users/search?q=blocked&page=1&size=20")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(0));

        // Xem hồ sơ công khai: Guest -> friendshipStatus = null; SELF/ACCEPTED/PENDING_OUTGOING/PENDING_INCOMING đúng; BLOCKED/MOD/SUSPENDED -> 404
        mockMvc.perform(get("/api/v1/users/friend_lan"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value(nullValue()));

        mockMvc.perform(get("/api/v1/users/viewer_an").header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("SELF"));

        mockMvc.perform(get("/api/v1/users/friend_lan").header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("ACCEPTED"));

        mockMvc.perform(get("/api/v1/users/pending_out").header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("PENDING_OUTGOING"));

        mockMvc.perform(get("/api/v1/users/pending_in").header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.friendshipStatus").value("PENDING_INCOMING"));

        mockMvc.perform(get("/api/v1/users/blocked_user").header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/users/mod_lan").header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/users/suspended_user").header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isNotFound());
    }

    @Test
    void rateLimitFilterEnforcesNewAccountTierDuplicateBodyAndStrikeCooldown() throws Exception {
        // Tài khoản mới (< 24h) có ngưỡng POST /posts là 2 lần / 10 phút -> lần 3 bị 429 + Retry-After
        UserEntity newUser = seedAccount("newbie", "newbie@vikids.local", "User1234!", "Newbie", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusHours(1));
        String newToken = jwtTokenProvider.generateToken(newUser.getId(), newUser.getUsername(), "USER").token();

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Bài viết số một\"}"))
                .andExpect(status().is(not(429)));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Bài viết số hai\"}"))
                .andExpect(status().is(not(429)));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Bài viết số ba\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));

        // Tài khoản cũ (>= 24h) gửi lặp cùng nội dung chuẩn hóa 3 lần -> Lớp 2 chặn 429 ngay lần 3 (dù Lớp 1 cho 5 lần)
        UserEntity oldUser = seedAccount("veteran", "vet@vikids.local", "User1234!", "Veteran", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(5));
        String oldToken = jwtTokenProvider.generateToken(oldUser.getId(), oldUser.getUsername(), "USER").token();

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Spam nội dung lặp\"}"))
                .andExpect(status().is(not(429)));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"  SPAM   nội dung lặp   \"}"))
                .andExpect(status().is(not(429)));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + oldToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"spam nội dung lặp\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        // Lớp 3 Strike Cooldown: chặn đăng bài / upload ảnh 429 nhưng vẫn cho gọi GET /auth/me bình thường
        UserEntity cooledUser = seedAccount("cooled", "cooled@vikids.local", "User1234!", "Cooled", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusDays(5));
        String cooledToken = jwtTokenProvider.generateToken(cooledUser.getId(), cooledUser.getUsername(), "USER").token();
        rateLimitFilter.setUserCooldown(cooledUser.getId(), Duration.ofMinutes(15));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + cooledToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Thử đăng khi đang cooldown\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + cooledToken))
                .andExpect(status().isOk());
    }

    @Test
    void rateLimitFilterPreservesFailClosedAuthAndRoleBoundaries() throws Exception {
        OffsetDateTime oldDate = OffsetDateTime.now(ZoneOffset.UTC).minusDays(3);
        UserEntity mod = seedAccount("mod_rl", "mod_rl@vikids.local", "Mod12345!", "Mod RL", "MODERATOR", "ACTIVE", oldDate);
        UserEntity admin = seedAccount("admin_rl", "admin_rl@vikids.local", "Admin123!", "Admin RL", "ADMIN", "ACTIVE", oldDate);

        String modToken = jwtTokenProvider.generateToken(mod.getId(), mod.getUsername(), "MODERATOR").token();
        String adminToken = jwtTokenProvider.generateToken(admin.getId(), admin.getUsername(), "ADMIN").token();

        // Request chưa đăng nhập gọi POST /api/v1/posts nhiều lần (> ngưỡng 5) luôn trả 401, không bị 429
        for (int i = 0; i < 8; i++) {
            mockMvc.perform(post("/api/v1/posts")
                            .with(req -> {
                                req.setRemoteAddr("10.10.0.5");
                                return req;
                            })
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Chưa đăng nhập số " + i + "\"}"))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        }

        // MODERATOR và ADMIN gọi POST /api/v1/posts nhiều lần (> ngưỡng 5) không bị RateLimitFilter trả 429
        for (String staffToken : List.of(modToken, adminToken)) {
            for (int i = 0; i < 7; i++) {
                mockMvc.perform(post("/api/v1/posts")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken)
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"body\":\"Staff request " + i + "\"}"))
                        .andExpect(status().is(not(429)));
            }
        }
    }

    @Test
    void rateLimitFilterRejectsOversizedJsonPayloadWith413() throws Exception {
        OffsetDateTime oldDate = OffsetDateTime.now(ZoneOffset.UTC).minusDays(3);
        UserEntity user = seedAccount("bigpayload", "big@vikids.local", "User1234!", "Big Payload", "USER", "ACTIVE", oldDate);
        String token = jwtTokenProvider.generateToken(user.getId(), user.getUsername(), "USER").token();

        String oversizedJson = "{\"body\":\"" + "a".repeat(65 * 1024) + "\"}";

        // Vượt Content-Length > 64KB -> trả ngay 413 PAYLOAD_TOO_LARGE đúng định dạng JSON chuẩn
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversizedJson))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error").value("PAYLOAD_TOO_LARGE"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // Kể cả khi Content-Length khai báo nhỏ giả mạo, vòng đọc có trần cứng 64KB + 1 vẫn chặn 413
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header(HttpHeaders.CONTENT_LENGTH, "100")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(oversizedJson))
                .andExpect(status().isPayloadTooLarge())
                .andExpect(jsonPath("$.error").value("PAYLOAD_TOO_LARGE"));
    }

    @Test
    void rateLimitFilterBlocksIdempotencyBypassOnLayer1AndLayer2AndLimitsConversationCreate() throws Exception {
        // 1. Lặp Idempotency-Key đã tồn tại KHÔNG được vượt qua Rate Limit Lớp 1 (newbie ngưỡng 2/10p)
        UserEntity newbie = seedAccount("idem_new", "idem_new@vikids.local", "User1234!", "Idem New", "USER", "ACTIVE", OffsetDateTime.now(ZoneOffset.UTC).minusHours(1));
        String newbieToken = jwtTokenProvider.generateToken(newbie.getId(), newbie.getUsername(), "USER").token();
        String existingKey = "idem-existing-key-001";
        String exactBody = "Bài viết đã lưu trước đó";
        String exactPayload = "{\"body\":\"" + exactBody + "\"}";
        insertPostWithIdempotency(newbie.getId(), exactBody, existingKey, HashUtils.sha256Hex(exactPayload));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newbieToken)
                        .header("Idempotency-Key", existingKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exactPayload))
                .andExpect(status().is(not(429)));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newbieToken)
                        .header("Idempotency-Key", existingKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exactPayload))
                .andExpect(status().is(not(429)));

        // Lần thứ 3 cùng Idempotency-Key vẫn bị Lớp 1 chặn 429
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newbieToken)
                        .header("Idempotency-Key", existingKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(exactPayload))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));

        // 2. Key cũ với body khác KHÔNG được miễn đếm Lớp 2; key cũ khớp hoàn toàn thì miễn đếm Lớp 2 (vẫn đếm Lớp 1)
        OffsetDateTime oldDate = OffsetDateTime.now(ZoneOffset.UTC).minusDays(4);
        UserEntity vet = seedAccount("idem_vet", "idem_vet@vikids.local", "User1234!", "Idem Vet", "USER", "ACTIVE", oldDate);
        String vetToken = jwtTokenProvider.generateToken(vet.getId(), vet.getUsername(), "USER").token();
        String vetKey = "idem-vet-key-002";
        String vetSavedBody = "Nội dung hợp lệ ban đầu";
        String vetSavedPayload = "{\"body\":\"" + vetSavedBody + "\"}";
        insertPostWithIdempotency(vet.getId(), vetSavedBody, vetKey, HashUtils.sha256Hex(vetSavedPayload));

        // Gửi 3 lần replay hợp lệ -> miễn Lớp 2 nên không bị 429 ở lần 3
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/posts")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + vetToken)
                            .header("Idempotency-Key", vetKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(vetSavedPayload))
                    .andExpect(status().is(not(429)));
        }

        // Key cũ nhưng body khác -> không phải replay hợp lệ nên Lớp 2 vẫn đếm và chặn 429 ở lần 3
        UserEntity vet2 = seedAccount("idem_vet2", "idem_vet2@vikids.local", "User1234!", "Idem Vet 2", "USER", "ACTIVE", oldDate);
        String vet2Token = jwtTokenProvider.generateToken(vet2.getId(), vet2.getUsername(), "USER").token();
        insertPostWithIdempotency(vet2.getId(), "Nội dung cũ", "idem-mismatch-key", HashUtils.sha256Hex("{\"body\":\"Nội dung cũ\"}"));

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/api/v1/posts")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + vet2Token)
                            .header("Idempotency-Key", "idem-mismatch-key")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Spam dùng lại key cũ\"}"))
                    .andExpect(status().is(not(429)));
        }
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + vet2Token)
                        .header("Idempotency-Key", "idem-mismatch-key")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Spam dùng lại key cũ\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER));

        // 3. Rate Limit cho POST /api/v1/conversations (newbie < 24h ngưỡng 5/10p -> lần 6 trả 429)
        for (int i = 0; i < 5; i++) {
            mockMvc.perform(post("/api/v1/conversations")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + newbieToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"type\":\"GROUP\",\"name\":\"Nhóm " + i + "\"}"))
                    .andExpect(status().is(not(429)));
        }
        mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + newbieToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"GROUP\",\"name\":\"Nhóm vượt ngưỡng\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));
    }

    private void insertPostWithIdempotency(UUID authorId, String body, String createKey, String requestHash) {
        jdbcTemplate.update(
                "INSERT INTO posts (id, author_id, body, create_key, request_hash) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), authorId, body, createKey, requestHash
        );
    }

    @Test
    void edgeCasesForSearchWithoutQueryPartialUpdateValidationBenignBioReservedUsernameAndMvcErrors() throws Exception {
        OffsetDateTime oldDate = OffsetDateTime.now(ZoneOffset.UTC).minusDays(3);
        UserEntity viewer = seedAccount("edge_viewer", "edge_viewer@vikids.local", "User1234!", "Edge Viewer", "USER", "ACTIVE", oldDate);
        UserEntity target = seedAccount("edge_friend", "edge_friend@vikids.local", "User1234!", "Bạn Lan", "USER", "ACTIVE", oldDate);
        UserEntity blocked = seedAccount("edge_blocked", "edge_blocked@vikids.local", "User1234!", "Người Chặn", "USER", "ACTIVE", oldDate);
        seedAccount("edge_mod", "edge_mod@vikids.local", "Mod12345!", "Mod Ẩn", "MODERATOR", "ACTIVE", oldDate);
        insertFriendship(viewer.getId(), blocked.getId(), viewer.getId(), "BLOCKED");

        String viewerToken = loginAndGetToken("edge_viewer", "User1234!");

        // 1. GET /api/v1/users/search không truyền q -> 200 OK, chỉ trả USER ACTIVE không bị chặn và khác chính mình
        mockMvc.perform(get("/api/v1/users/search")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].username").value("edge_friend"))
                .andExpect(jsonPath("$.items[0].displayName").value("Bạn Lan"));

        // 2. PATCH /api/v1/users/me gửi chuỗi trắng cho displayName / avatarUrl -> 400 VALIDATION_ERROR
        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"avatarUrl\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 3. Bio lành mạnh chứa từ tiếng Việt không dấu ("lon sữa") -> 200 OK (không chặn oan)
        mockMvc.perform(patch("/api/v1/users/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"bio\":\"Mình thích uống 1 lon sữa\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.bio").value("Mình thích uống 1 lon sữa"));

        // 4. Đăng ký username trùng đường dẫn tĩnh ("search") -> 400 VALIDATION_ERROR
        mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", "search",
                                "email", "search_reserved@vikids.local",
                                "password", "Password123!",
                                "displayName", "Reserved Search"
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 5. Gọi route không tồn tại -> 404 NOT_FOUND (không trả 500)
        mockMvc.perform(get("/api/v1/route-khong-ton-tai")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // 6. Thu hồi quyền PROFILE:READ của USER trong DB + evict cache -> GET /api/v1/users/{username} trả 403 FORBIDDEN
        try {
            jdbcTemplate.update(
                    "DELETE FROM permissions WHERE role_code = 'USER' AND function_code = 'PROFILE' AND command_code = 'READ'"
            );
            rbacPermissionService.evictRolePermissions("USER");

            mockMvc.perform(get("/api/v1/users/" + target.getUsername())
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + viewerToken))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));
        } finally {
            jdbcTemplate.update(
                    "INSERT INTO permissions (role_code, function_code, command_code) VALUES ('USER', 'PROFILE', 'READ') ON CONFLICT DO NOTHING"
            );
            rbacPermissionService.evictRolePermissions("USER");
        }
    }

    private UserEntity seedAccount(
            String username,
            String email,
            String rawPassword,
            String displayName,
            String roleCode,
            String status,
            OffsetDateTime createdAt
    ) {
        return transactionTemplate.execute(tx -> {
            UUID id = UUID.randomUUID();
            UserEntity user = new UserEntity(id, username, email, passwordEncoder.encode(rawPassword), createdAt);
            user.setStatus(status);
            UserEntity saved = userRepository.save(user);
            profileRepository.save(new ProfileEntity(saved, displayName, createdAt));
            userRoleRepository.save(new UserRoleEntity(id, roleCode, null, createdAt));
            return saved;
        });
    }

    private void insertFriendship(UUID a, UUID b, UUID requesterId, String status) {
        // So sánh theo chuỗi chuẩn RFC 4122 (unsigned) để khớp thứ tự kiểu uuid của PostgreSQL (ck_friendships_order)
        boolean aLessThanB = a.toString().compareTo(b.toString()) < 0;
        UUID low = aLessThanB ? a : b;
        UUID high = aLessThanB ? b : a;
        jdbcTemplate.update(
                "INSERT INTO friendships (user_low_id, user_high_id, requester_id, status) VALUES (?, ?, ?, ?)",
                low, high, requesterId, status
        );
    }

    private String loginAndGetToken(String usernameOrEmail, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", usernameOrEmail,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }
}
