package com.vikids.social.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.auth.service.TokenBlacklistService;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.DevDataSeeder;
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
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class RbacStrictSeparationIntegrationTest {

    private record EndpointCase(HttpMethod method, String path, String body) {}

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
    private RbacPermissionService rbacPermissionService;

    @Autowired
    private TokenBlacklistService tokenBlacklistService;

    @Autowired
    private DevDataSeeder devDataSeeder;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @BeforeEach
    void resetState() {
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
        clearAllCaches();
    }

    @Test
    void sharedAuthAndSseTicketEndpointsWorkForAllThreeRolesAndRejectGuest() throws Exception {
        devDataSeeder.seedDefaultAccounts();

        String userToken = loginAndGetToken("user1", "User1234!");
        String modToken = loginAndGetToken("mod1", "Mod12345!");
        String adminToken = loginAndGetToken("admin", "Admin123!");

        // Guest gọi nhóm AUTH bảo vệ & SSE ticket -> 401 UNAUTHORIZED
        mockMvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        mockMvc.perform(patch("/api/v1/auth/password")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"User1234!\",\"newPassword\":\"NewPass123!\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        mockMvc.perform(post("/api/v1/auth/logout"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        mockMvc.perform(post("/api/v1/events/ticket"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // Cả 3 vai trò đều dùng chung /auth/me và qua được URL-level cho POST /events/ticket
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + userToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("USER"))
                .andExpect(jsonPath("$.gradeLevel").value("PRIMARY"));

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + modToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MODERATOR"))
                .andExpect(jsonPath("$.bio").value(nullValue()))
                .andExpect(jsonPath("$.coverUrl").value(nullValue()))
                .andExpect(jsonPath("$.gradeLevel").value(nullValue()))
                .andExpect(jsonPath("$.interests.length()").value(0));

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("ADMIN"))
                .andExpect(jsonPath("$.bio").value(nullValue()))
                .andExpect(jsonPath("$.interests.length()").value(0));

        for (String token : List.of(userToken, modToken, adminToken)) {
            MvcResult ticketRes = mockMvc.perform(post("/api/v1/events/ticket")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.ticket").isNotEmpty())
                    .andExpect(jsonPath("$.expiresInSeconds").value(60))
                    .andReturn();
            String ticket = objectMapper.readTree(ticketRes.getResponse().getContentAsString()).get("ticket").asText();
            // GET /api/v1/events/stream mở ở tầng URL không cần Bearer header, xác thực one-time ticket tại SseController (RULE-S04)
            assertPassesSecurity(HttpMethod.GET, "/api/v1/events/stream?ticket=" + ticket, null, null);
        }

        // Ticket giả/không tồn tại phải bị SseController chặn fail-closed 401 UNAUTHORIZED
        assertUnauthorized(HttpMethod.GET, "/api/v1/events/stream?ticket=test-ticket", null);
    }

    @Test
    void socialEndpointsEnforceStrictUserOnlyAccessAndRejectModeratorAndAdminWith403() throws Exception {
        devDataSeeder.seedDefaultAccounts();

        String userToken = loginAndGetToken("user1", "User1234!");
        String modToken = loginAndGetToken("mod1", "Mod12345!");
        String adminToken = loginAndGetToken("admin", "Admin123!");
        String sampleId = UUID.randomUUID().toString();

        // 1. Nhóm đọc công khai MXH: Guest & USER được phép; MODERATOR & ADMIN bắt buộc 403 FORBIDDEN
        List<EndpointCase> guestReadableSocial = List.of(
                new EndpointCase(HttpMethod.GET, "/api/v1/users/user1", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/users/user1/posts", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/feed", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/posts/" + sampleId, null),
                new EndpointCase(HttpMethod.POST, "/api/v1/posts/" + sampleId + "/view", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/posts/" + sampleId + "/comments", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/groups", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/groups/" + sampleId, null),
                new EndpointCase(HttpMethod.GET, "/api/v1/groups/" + sampleId + "/posts", null)
        );

        for (EndpointCase ep : guestReadableSocial) {
            assertPassesSecurity(ep.method(), ep.path(), null, ep.body());
            assertPassesSecurity(ep.method(), ep.path(), userToken, ep.body());
            assertForbidden(ep.method(), ep.path(), modToken, ep.body());
            assertForbidden(ep.method(), ep.path(), adminToken, ep.body());
        }

        // 2. Nhóm MXH độc quyền USER: Guest -> 401; MODERATOR & ADMIN -> 403; USER qua bảo mật
        List<EndpointCase> userOnlySocial = List.of(
                new EndpointCase(HttpMethod.PATCH, "/api/v1/users/me", "{\"bio\":\"Xin chào\"}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/users/search?q=user", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/users/" + sampleId + "/block", null),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/users/" + sampleId + "/block", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/posts", "{\"body\":\"Bài viết kiểm thử\"}"),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/posts/" + sampleId, "{\"body\":\"Sửa bài\"}"),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/posts/" + sampleId, null),
                new EndpointCase(HttpMethod.POST, "/api/v1/posts/" + sampleId + "/like", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/posts/" + sampleId + "/comments", "{\"body\":\"Bình luận\"}"),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/comments/" + sampleId, "{\"body\":\"Sửa bình luận\"}"),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/comments/" + sampleId, null),
                new EndpointCase(HttpMethod.POST, "/api/v1/comments/" + sampleId + "/like", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/media/upload", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/me/moderation-items", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/friends", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/friends/requests", "{\"targetUserId\":\"" + sampleId + "\"}"),
                new EndpointCase(HttpMethod.POST, "/api/v1/friends/requests/" + sampleId + "/accept", null),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/friends/" + sampleId, null),
                new EndpointCase(HttpMethod.GET, "/api/v1/conversations", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/conversations", "{\"type\":\"GROUP\",\"name\":\"Nhóm học\"}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/conversations/" + sampleId + "/members", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/conversations/" + sampleId + "/messages", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/conversations/" + sampleId + "/messages", "{\"body\":\"Chào bạn\"}"),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/conversations/" + sampleId, "{\"name\":\"Đổi tên\"}"),
                new EndpointCase(HttpMethod.POST, "/api/v1/conversations/" + sampleId + "/read", null),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/conversations/" + sampleId + "/members/" + sampleId, null),
                new EndpointCase(HttpMethod.POST, "/api/v1/groups", "{\"name\":\"CLB Khoa học\",\"privacy\":\"PUBLIC\"}"),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/groups/" + sampleId, "{\"name\":\"CLB Mới\"}"),
                new EndpointCase(HttpMethod.POST, "/api/v1/groups/" + sampleId + "/join", null),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/groups/" + sampleId + "/leave", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/groups/" + sampleId + "/members", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/groups/" + sampleId + "/members", "{\"userIds\":[]}"),
                new EndpointCase(HttpMethod.POST, "/api/v1/groups/" + sampleId + "/members/" + sampleId + "/approve", null),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/groups/" + sampleId + "/members/" + sampleId, null),
                new EndpointCase(HttpMethod.POST, "/api/v1/reports", "{\"entityType\":\"POST\",\"entityId\":\"" + sampleId + "\",\"reason\":\"Vi phạm\"}"),
                new EndpointCase(HttpMethod.POST, "/api/v1/appeals", "{\"entityType\":\"POST\",\"entityId\":\"" + sampleId + "\",\"reason\":\"Kháng nghị\"}")
        );

        for (EndpointCase ep : userOnlySocial) {
            assertUnauthorized(ep.method(), ep.path(), ep.body());
            assertForbidden(ep.method(), ep.path(), modToken, ep.body());
            assertForbidden(ep.method(), ep.path(), adminToken, ep.body());
            assertPassesSecurity(ep.method(), ep.path(), userToken, ep.body());
        }

        // 3. Nhánh đặc biệt GET /api/v1/media/{mediaId}: Guest, USER (MEDIA:READ), MODERATOR (MEDIA_EVIDENCE:READ) qua; ADMIN -> 403
        String mediaPath = "/api/v1/media/" + sampleId;
        assertPassesSecurity(HttpMethod.GET, mediaPath, null, null);
        assertPassesSecurity(HttpMethod.GET, mediaPath, userToken, null);
        assertPassesSecurity(HttpMethod.GET, mediaPath, modToken, null);
        assertForbidden(HttpMethod.GET, mediaPath, adminToken, null);
    }

    @Test
    void moderationEndpointsAreExclusiveToModeratorAndBlockGuestUserAndAdmin() throws Exception {
        devDataSeeder.seedDefaultAccounts();

        String userToken = loginAndGetToken("user1", "User1234!");
        String modToken = loginAndGetToken("mod1", "Mod12345!");
        String adminToken = loginAndGetToken("admin", "Admin123!");
        String sampleId = UUID.randomUUID().toString();

        List<EndpointCase> moderationEndpoints = List.of(
                new EndpointCase(HttpMethod.PATCH, "/api/v1/moderation/me/duty", "{\"onDuty\":true}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/moderation/queue", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/moderation/queue/stats", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/moderation/queue/next", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/moderation/POST/" + sampleId, null),
                new EndpointCase(HttpMethod.POST, "/api/v1/moderation/POST/" + sampleId + "/claim", null),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/moderation/POST/" + sampleId + "/claim", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/moderation/POST/" + sampleId + "/decision", "{\"action\":\"APPROVE\",\"reason\":\"An toàn\"}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/moderation/appeals", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/moderation/appeals/" + sampleId + "/resolve", "{\"outcome\":\"UPHELD\",\"resolutionReason\":\"Hợp lệ\"}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/moderation/audit-logs", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/moderation/future-subpath", null)
        );

        for (EndpointCase ep : moderationEndpoints) {
            assertUnauthorized(ep.method(), ep.path(), ep.body());
            assertForbidden(ep.method(), ep.path(), userToken, ep.body());
            // Chứng minh ADMIN KHÔNG kế thừa quyền Kiểm duyệt của MODERATOR (RULE-S01)
            assertForbidden(ep.method(), ep.path(), adminToken, ep.body());
            assertPassesSecurity(ep.method(), ep.path(), modToken, ep.body());
        }
    }

    @Test
    void adminEndpointsAndActuatorMetricsAreExclusiveToAdminAndBlockGuestUserAndModerator() throws Exception {
        devDataSeeder.seedDefaultAccounts();

        String userToken = loginAndGetToken("user1", "User1234!");
        String modToken = loginAndGetToken("mod1", "Mod12345!");
        String adminToken = loginAndGetToken("admin", "Admin123!");
        String sampleId = UUID.randomUUID().toString();

        List<EndpointCase> adminEndpoints = List.of(
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/users", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/admin/users", "{}"),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/admin/users/" + sampleId + "/role", "{\"role\":\"MODERATOR\",\"reason\":\"Bổ nhiệm\"}"),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/admin/users/" + sampleId + "/status", "{\"status\":\"SUSPENDED\",\"reason\":\"Vi phạm\"}"),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/admin/users/" + sampleId + "/duty", "{\"onDuty\":false,\"reason\":\"Hết ca\"}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/roles", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/roles/USER/permissions", null),
                new EndpointCase(HttpMethod.POST, "/api/v1/admin/roles/USER/permissions", "{\"functionCode\":\"POST\",\"commandCode\":\"READ\",\"reason\":\"Test\"}"),
                new EndpointCase(HttpMethod.DELETE, "/api/v1/admin/roles/USER/permissions/POST/READ?reason=Test", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/groups", null),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/admin/groups/" + sampleId + "/status", "{\"status\":\"SUSPENDED\",\"reason\":\"Vi phạm\"}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/system/stats", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/policies", null),
                new EndpointCase(HttpMethod.PATCH, "/api/v1/admin/policies/active", "{}"),
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/audit-logs", null),
                new EndpointCase(HttpMethod.GET, "/api/v1/admin/future-subpath", null)
        );

        for (EndpointCase ep : adminEndpoints) {
            assertUnauthorized(ep.method(), ep.path(), ep.body());
            assertForbidden(ep.method(), ep.path(), userToken, ep.body());
            assertForbidden(ep.method(), ep.path(), modToken, ep.body());
            assertPassesSecurity(ep.method(), ep.path(), adminToken, ep.body());
        }

        // /actuator/metrics chỉ mở cho ADMIN có quyền ADMIN_SYSTEM:READ
        assertUnauthorized(HttpMethod.GET, "/actuator/metrics", null);
        assertForbidden(HttpMethod.GET, "/actuator/metrics", userToken, null);
        assertForbidden(HttpMethod.GET, "/actuator/metrics", modToken, null);
        mockMvc.perform(get("/actuator/metrics").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isOk());
    }

    @Test
    void revokingPermissionsInDatabaseAfterCacheEvictFailsClosedWith403() throws Exception {
        devDataSeeder.seedDefaultAccounts();

        String userToken = loginAndGetToken("user1", "User1234!");
        String modToken = loginAndGetToken("mod1", "Mod12345!");
        String adminToken = loginAndGetToken("admin", "Admin123!");
        String sampleId = UUID.randomUUID().toString();

        try {
            // 1. Thu hồi MODERATION_QUEUE:READ & MEDIA_EVIDENCE:READ của MODERATOR -> 403 ngay sau evict cache
            deletePermission("MODERATOR", "MODERATION_QUEUE", "READ");
            deletePermission("MODERATOR", "MEDIA_EVIDENCE", "READ");
            rbacPermissionService.evictRolePermissions("MODERATOR");

            assertForbidden(HttpMethod.GET, "/api/v1/moderation/queue", modToken, null);
            assertForbidden(HttpMethod.GET, "/api/v1/media/" + sampleId, modToken, null);

            // 2. Thu hồi ADMIN_USER:READ & ADMIN_SYSTEM:READ của ADMIN -> 403 ngay sau evict cache
            deletePermission("ADMIN", "ADMIN_USER", "READ");
            deletePermission("ADMIN", "ADMIN_SYSTEM", "READ");
            rbacPermissionService.evictRolePermissions("ADMIN");

            assertForbidden(HttpMethod.GET, "/api/v1/admin/users", adminToken, null);
            assertForbidden(HttpMethod.GET, "/actuator/metrics", adminToken, null);

            // 3. Thu hồi FEED:READ của USER -> USER bị 403 trên /feed, Guest vẫn qua URL-level
            deletePermission("USER", "FEED", "READ");
            rbacPermissionService.evictRolePermissions("USER");

            assertForbidden(HttpMethod.GET, "/api/v1/feed", userToken, null);
            assertPassesSecurity(HttpMethod.GET, "/api/v1/feed", null, null);
        } finally {
            restorePermission("MODERATOR", "MODERATION_QUEUE", "READ");
            restorePermission("MODERATOR", "MEDIA_EVIDENCE", "READ");
            restorePermission("ADMIN", "ADMIN_USER", "READ");
            restorePermission("ADMIN", "ADMIN_SYSTEM", "READ");
            restorePermission("USER", "FEED", "READ");
            rbacPermissionService.evictAllRolePermissions();
        }
    }

    @Test
    void suspendedAccountIsRejectedAtLoginAndJwtFilterAcrossProtectedAndPublicReadEndpoints() throws Exception {
        devDataSeeder.seedDefaultAccounts();
        UserEntity user1 = userRepository.findByUsernameIgnoreCase("user1").orElseThrow();

        String activeToken = loginAndGetToken("user1", "User1234!");
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + activeToken))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/users/user1").header(HttpHeaders.AUTHORIZATION, "Bearer " + activeToken))
                .andExpect(status().isOk());

        // Chuyển tài khoản sang SUSPENDED và evict cache -> chặn tức thì mọi đường vào
        user1.setStatus("SUSPENDED");
        userRepository.save(user1);
        rbacPermissionService.evictUserAuthState(user1.getId());

        // 1. Đăng nhập đúng mật khẩu -> 401 UNAUTHORIZED (định dạng JSON chuẩn docs/04)
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", "user1",
                                "password", "User1234!"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message", containsString("tạm khóa")))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // 2. Đăng nhập sai mật khẩu -> vẫn trả thông báo chung chống User Enumeration
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", "user1",
                                "password", "WrongPass!"
                        ))))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").value("Tên đăng nhập hoặc mật khẩu không chính xác"));

        // 3. JWT cũ gọi endpoint bảo vệ -> 401 UNAUTHORIZED ngay tại JwtAuthenticationFilter
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + activeToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message", containsString("tạm khóa")))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        // 4. JWT cũ gọi endpoint đọc công khai Guest/USER -> KHÔNG bị hạ cấp thành Guest (200), phải 401 UNAUTHORIZED
        mockMvc.perform(get("/api/v1/users/user1").header(HttpHeaders.AUTHORIZATION, "Bearer " + activeToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message", containsString("tạm khóa")));

        mockMvc.perform(get("/api/v1/feed").header(HttpHeaders.AUTHORIZATION, "Bearer " + activeToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // 5. Endpoint bootstrap /actuator/health vẫn truy cập bình thường
        mockMvc.perform(get("/actuator/health").header(HttpHeaders.AUTHORIZATION, "Bearer " + activeToken))
                .andExpect(status().isOk());

        // 6. MODERATOR và ADMIN bị SUSPENDED bị chặn ngay 401 trên /moderation/queue, /admin/users, /actuator/metrics
        UserEntity mod1 = userRepository.findByUsernameIgnoreCase("mod1").orElseThrow();
        UserEntity admin = userRepository.findByUsernameIgnoreCase("admin").orElseThrow();
        String modToken = loginAndGetToken("mod1", "Mod12345!");
        String adminToken = loginAndGetToken("admin", "Admin123!");

        mod1.setStatus("SUSPENDED");
        userRepository.save(mod1);
        rbacPermissionService.evictUserAuthState(mod1.getId());

        admin.setStatus("SUSPENDED");
        userRepository.save(admin);
        rbacPermissionService.evictUserAuthState(admin.getId());

        mockMvc.perform(get("/api/v1/moderation/queue").header(HttpHeaders.AUTHORIZATION, "Bearer " + modToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message", containsString("tạm khóa")))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        mockMvc.perform(get("/api/v1/admin/users").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message", containsString("tạm khóa")))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());

        mockMvc.perform(get("/actuator/metrics").header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message", containsString("tạm khóa")))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    @Test
    void invalidRevokedAndSuspendedRevokedBearerTokensFailClosedWith401OnPublicReadEndpoints() throws Exception {
        devDataSeeder.seedDefaultAccounts();
        UserEntity admin = userRepository.findByUsernameIgnoreCase("admin").orElseThrow();
        UserEntity user1 = userRepository.findByUsernameIgnoreCase("user1").orElseThrow();
        UserEntity user2 = userRepository.findByUsernameIgnoreCase("user2").orElseThrow();
        String sampleMediaId = UUID.randomUUID().toString();

        List<String> publicReadPaths = List.of(
                "/api/v1/users/user1",
                "/api/v1/feed",
                "/api/v1/media/" + sampleMediaId
        );

        // 1. JWT bị thu hồi sau logout -> 401 UNAUTHORIZED (tuyệt đối không hạ cấp về Guest 200)
        String loggedOutToken = loginAndGetToken("user1", "User1234!");
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + loggedOutToken))
                .andExpect(status().isOk());

        for (String path : publicReadPaths) {
            assertUnauthorizedWithBearer(HttpMethod.GET, path, loggedOutToken);
        }

        // 2. JWT bị thu hồi sau replaceEffectiveRole -> 401 UNAUTHORIZED trên cả endpoint đọc công khai
        String roleSwitchedToken = loginAndGetToken("user2", "User1234!");
        rbacPermissionService.replaceEffectiveRole(user2.getId(), Role.MODERATOR, admin.getId(), true);

        for (String path : publicReadPaths) {
            assertUnauthorizedWithBearer(HttpMethod.GET, path, roleSwitchedToken);
        }

        // 3. JWT sai chữ ký & JWT hỏng định dạng -> 401 UNAUTHORIZED
        String tamperedToken = loggedOutToken.substring(0, loggedOutToken.length() - 4) + "AAAA";
        String malformedToken = "not-a-valid-jwt-token";
        for (String badToken : List.of(tamperedToken, malformedToken)) {
            for (String path : publicReadPaths) {
                assertUnauthorizedWithBearer(HttpMethod.GET, path, badToken);
            }
        }

        // 4. Tài khoản SUSPENDED kèm JWT đã bị thu hồi -> 401 UNAUTHORIZED (không lọt qua chốt SUSPENDED về Guest)
        String suspendedUserToken = loginAndGetToken("user1", "User1234!");
        user1.setStatus("SUSPENDED");
        userRepository.save(user1);
        rbacPermissionService.evictUserAuthState(user1.getId());
        tokenBlacklistService.revokeAllUserTokensBefore(user1.getId(), Instant.now().plusMillis(1));

        for (String path : publicReadPaths) {
            assertUnauthorizedWithBearer(HttpMethod.GET, path, suspendedUserToken);
        }
    }

    @Test
    void singleEffectiveRoleInvariantFailsClosedOnCorruptedRolesAndRoleSwitchRevokesOldJwt() throws Exception {
        devDataSeeder.seedDefaultAccounts();
        UserEntity admin = userRepository.findByUsernameIgnoreCase("admin").orElseThrow();
        UserEntity user1 = userRepository.findByUsernameIgnoreCase("user1").orElseThrow();
        UserEntity user2 = userRepository.findByUsernameIgnoreCase("user2").orElseThrow();

        // 1. Tài khoản có 0 vai trò trong user_roles -> fail-closed 401 ở login và JWT
        String user1Token = loginAndGetToken("user1", "User1234!");
        jdbcTemplate.update("DELETE FROM user_roles WHERE user_id = ?", user1.getId());
        rbacPermissionService.evictUserAuthState(user1.getId());

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usernameOrEmail\":\"user1\",\"password\":\"User1234!\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // 2. Tài khoản bị chèn 2 vai trò (USER + MODERATOR) -> fail-closed 401 (tuyệt đối không gộp quyền) & ẩn khỏi hồ sơ công khai
        String user2Token = loginAndGetToken("user2", "User1234!");
        jdbcTemplate.update(
                "INSERT INTO user_roles (user_id, role_code) VALUES (?, 'MODERATOR')",
                user2.getId()
        );
        rbacPermissionService.evictUserAuthState(user2.getId());
        clearProfileCache();

        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"usernameOrEmail\":\"user2\",\"password\":\"User1234!\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/users/user2"))
                .andExpect(status().isNotFound());

        // 3. Chuyển vai trò nguyên tử bằng replaceEffectiveRole (user2 -> MODERATOR): đúng 1 dòng user_roles, JWT cũ 401, JWT mới theo MODERATOR
        rbacPermissionService.replaceEffectiveRole(user2.getId(), Role.MODERATOR, admin.getId(), true);

        assertThat(userRoleRepository.findRoleCodesByUserId(user2.getId())).containsExactly("MODERATOR");
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isUnauthorized());

        String promotedModToken = loginAndGetToken("user2", "User1234!");
        assertPassesSecurity(HttpMethod.GET, "/api/v1/moderation/queue", promotedModToken, null);
        assertForbidden(HttpMethod.PATCH, "/api/v1/users/me", promotedModToken, "{\"bio\":\"blocked\"}");

        // 4. replaceEffectiveRole với userId không tồn tại -> ném ResourceNotFoundException (không lỗi FK 409)
        assertThatThrownBy(() -> rbacPermissionService.replaceEffectiveRole(
                UUID.randomUUID(), Role.MODERATOR, admin.getId(), true
        )).isInstanceOf(ResourceNotFoundException.class);

        // 5. Nếu transaction ngoài bị rollback -> không thu hồi nhầm JWT hiện tại của người dùng
        transactionTemplate.executeWithoutResult(status -> {
            rbacPermissionService.replaceEffectiveRole(user2.getId(), Role.USER, admin.getId(), true);
            status.setRollbackOnly();
        });
        assertThat(userRoleRepository.findRoleCodesByUserId(user2.getId())).containsExactly("MODERATOR");
        mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + promotedModToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("MODERATOR"));
    }

    @Test
    void devDataSeederCreatesFiveAccountsWithFullSchemaAndIsIdempotentOnRerun() throws Exception {
        // DB đang trống từ @BeforeEach -> chạy seed lần 1
        devDataSeeder.seedDefaultAccounts();

        assertThat(userRepository.count()).isEqualTo(5);
        assertThat(profileRepository.count()).isEqualTo(5);
        assertThat(userRoleRepository.count()).isEqualTo(5);

        Map<String, List<String>> expectedAccounts = Map.of(
                "admin", List.of("admin@vikids.local", "Admin123!", "ADMIN"),
                "mod1", List.of("mod1@vikids.local", "Mod12345!", "MODERATOR"),
                "mod2", List.of("mod2@vikids.local", "Mod12345!", "MODERATOR"),
                "user1", List.of("user1@vikids.local", "User1234!", "USER"),
                "user2", List.of("user2@vikids.local", "User1234!", "USER")
        );

        for (Map.Entry<String, List<String>> entry : expectedAccounts.entrySet()) {
            String username = entry.getKey();
            String email = entry.getValue().get(0);
            String password = entry.getValue().get(1);
            String expectedRole = entry.getValue().get(2);

            UserEntity user = userRepository.findByUsernameIgnoreCase(username).orElseThrow();
            assertThat(user.getEmail()).isEqualTo(email);
            assertThat(user.getStatus()).isEqualTo("ACTIVE");
            assertThat(passwordEncoder.matches(password, user.getPasswordHash())).isTrue();

            ProfileEntity profile = profileRepository.findById(user.getId()).orElseThrow();
            assertThat(profile.getDisplayName()).isNotBlank();
            assertThat(ProfilePresets.isValidAvatar(profile.getAvatarUrl())).isTrue();
            if ("USER".equals(expectedRole)) {
                assertThat(ProfilePresets.isValidCover(profile.getCoverUrl())).isTrue();
                assertThat(profile.getInterests()).isNotEmpty();
                assertThat(profile.getInterests()).allMatch(ProfilePresets::isValidInterest);
            }

            assertThat(userRoleRepository.findRoleCodesByUserId(user.getId())).containsExactly(expectedRole);

            // Cả 5 tài khoản đều đăng nhập thành công và gọi /auth/me đúng vai trò
            String token = loginAndGetToken(username, password);
            mockMvc.perform(get("/api/v1/auth/me").header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.username").value(username))
                    .andExpect(jsonPath("$.role").value(expectedRole));
        }

        // Chỉnh sửa profile của user1 rồi chạy seed lần 2 -> idempotent, không lỗi, không tạo trùng, không ghi đè
        UserEntity user1 = userRepository.findByUsernameIgnoreCase("user1").orElseThrow();
        ProfileEntity user1Profile = profileRepository.findById(user1.getId()).orElseThrow();
        user1Profile.setDisplayName("Minh An Đã Tùy Chỉnh");
        profileRepository.save(user1Profile);

        devDataSeeder.seedDefaultAccounts();

        assertThat(userRepository.count()).isEqualTo(5);
        assertThat(profileRepository.count()).isEqualTo(5);
        assertThat(userRoleRepository.count()).isEqualTo(5);
        assertThat(profileRepository.findById(user1.getId()).orElseThrow().getDisplayName())
                .isEqualTo("Minh An Đã Tùy Chỉnh");

        // Xóa thử profile & user_role của mod2 rồi chạy seed lần 3 -> tự khôi phục bản ghi thiếu, evict userProfiles cache, tổng vẫn = 5
        UserEntity mod2 = userRepository.findByUsernameIgnoreCase("mod2").orElseThrow();
        Cache profileCache = cacheManager.getCache(CacheConfig.CACHE_USER_PROFILES);
        assertThat(profileCache).isNotNull();
        profileCache.put("mod2", "stale-profile-entry");

        jdbcTemplate.update("DELETE FROM profiles WHERE user_id = ?", mod2.getId());
        jdbcTemplate.update("DELETE FROM user_roles WHERE user_id = ?", mod2.getId());

        devDataSeeder.seedDefaultAccounts();

        assertThat(profileRepository.findById(mod2.getId())).isPresent();
        assertThat(profileCache.get("mod2")).isNull();
        assertThat(userRoleRepository.findRoleCodesByUserId(mod2.getId())).containsExactly("MODERATOR");
        assertThat(userRepository.count()).isEqualTo(5);
    }

    @Test
    void moderationPreviewRemainsAccessibleInLocalProfile() throws Exception {
        // Ở profile local, POST /api/v1/moderation/preview mở ở SecurityConfig (không bị 401/403 từ SecurityFilterChain)
        mockMvc.perform(post("/api/v1/moderation/preview")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
    }

    private void assertUnauthorized(HttpMethod method, String path, String body) throws Exception {
        mockMvc.perform(buildRequest(method, path, null, body))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    private void assertUnauthorizedWithBearer(HttpMethod method, String path, String bearerToken) throws Exception {
        mockMvc.perform(buildRequest(method, path, bearerToken, null))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"))
                .andExpect(jsonPath("$.message").isNotEmpty())
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    private void assertForbidden(HttpMethod method, String path, String bearerToken, String body) throws Exception {
        mockMvc.perform(buildRequest(method, path, bearerToken, body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"))
                .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    private void assertPassesSecurity(HttpMethod method, String path, String bearerToken, String body) throws Exception {
        mockMvc.perform(buildRequest(method, path, bearerToken, body))
                .andExpect(status().is(not(401)))
                .andExpect(status().is(not(403)));
    }

    private MockHttpServletRequestBuilder buildRequest(HttpMethod method, String path, String bearerToken, String body) {
        MockHttpServletRequestBuilder builder = request(method, path);
        if (bearerToken != null) {
            builder.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
        }
        if (body != null) {
            builder.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return builder;
    }

    private String loginAndGetToken(String usernameOrEmail, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", usernameOrEmail,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("accessToken").asText();
    }

    private void deletePermission(String roleCode, String functionCode, String commandCode) {
        jdbcTemplate.update(
                "DELETE FROM permissions WHERE role_code = ? AND function_code = ? AND command_code = ?",
                roleCode, functionCode, commandCode
        );
    }

    private void restorePermission(String roleCode, String functionCode, String commandCode) {
        jdbcTemplate.update(
                "INSERT INTO permissions (role_code, function_code, command_code) VALUES (?, ?, ?) ON CONFLICT DO NOTHING",
                roleCode, functionCode, commandCode
        );
    }

    private void clearAllCaches() {
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    private void clearProfileCache() {
        Cache cache = cacheManager.getCache("userProfiles");
        if (cache != null) {
            cache.clear();
        }
    }
}
