package com.vikids.social.group;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.friendship.FriendshipEntity;
import com.vikids.social.friendship.FriendshipId;
import com.vikids.social.friendship.FriendshipRepository;
import com.vikids.social.group.service.GroupPermissionService;
import com.vikids.social.post.PostService;
import com.vikids.social.user.ProfileEntity;
import com.vikids.social.user.ProfileRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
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

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class GroupIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DevDataSeeder devDataSeeder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProfileRepository profileRepository;

    @Autowired
    private UserRoleRepository userRoleRepository;

    @Autowired
    private FriendshipRepository friendshipRepository;

    @Autowired
    private GroupPermissionService groupPermissionService;

    @Autowired
    private PostService postService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private UUID user1Id;
    private UUID user2Id;
    private UUID user3Id;
    private UUID user4Id;
    private String user1Token;
    private String user2Token;
    private String user3Token;
    private String user4Token;
    private String mod1Token;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        cleanupDatabase();
        clearAllCaches();

        devDataSeeder.seedDefaultAccounts();
        createSocialUser(UUID.randomUUID(), "user3", "user3@vikids.local", "Trần Minh Khoa", UserStatus.ACTIVE.name());
        createSocialUser(UUID.randomUUID(), "user4", "user4@vikids.local", "Phạm Gia Hân", UserStatus.ACTIVE.name());

        // Lùi created_at > 24h để tránh chạm ngưỡng tài khoản mới (< 24h) trong các kịch bản tổng hợp
        jdbcTemplate.execute("UPDATE users SET created_at = NOW() - INTERVAL '48 hours'");

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        user3Id = userRepository.findByUsernameIgnoreCase("user3").orElseThrow().getId();
        user4Id = userRepository.findByUsernameIgnoreCase("user4").orElseThrow().getId();

        user1Token = loginAndGetToken("user1", "User1234!");
        user2Token = loginAndGetToken("user2", "User1234!");
        user3Token = loginAndGetToken("user3", "User1234!");
        user4Token = loginAndGetToken("user4", "User1234!");
        mod1Token = loginAndGetToken("mod1", "Mod12345!");
        adminToken = loginAndGetToken("admin", "Admin123!");
    }

    @AfterEach
    void tearDown() {
        cleanupDatabase();
        clearAllCaches();
    }

    // =========================================================================
    // 1. Tạo nhóm, validation, tìm kiếm ?q=&filter=all|joined & ẩn SUSPENDED/ARCHIVED
    // =========================================================================

    @Test
    void createAndSearchGroups_validationAndSuspendedArchivedHidden() throws Exception {
        String validAvatar = ProfilePresets.GROUP_AVATARS.getFirst();

        // Từ chối name/description chứa từ cấm, avatar ngoài whitelist và privacy không hợp lệ -> 400
        mockMvc.perform(post("/api/v1/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "Nhóm nói bậy đmm",
                                "privacy", "PUBLIC"
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "CLB Mỹ thuật",
                                "description", "Mô tả chứa từ cấm fuck",
                                "privacy", "PUBLIC"
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "CLB Mỹ thuật",
                                "avatarUrl", "https://evil.example/hack.png",
                                "privacy", "PUBLIC"
                        ))))
                .andExpect(status().isBadRequest());

        mockMvc.perform(post("/api/v1/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "CLB Mỹ thuật",
                                "privacy", "SECRET"
                        ))))
                .andExpect(status().isBadRequest());

        // Tạo nhóm PUBLIC & PRIVATE hợp lệ -> 201 Created, người tạo là OWNER / APPROVED
        UUID publicGroupId = createGroupAndGetId(user1Token, "CLB Khoa Học Vui", "Thí nghiệm an toàn", validAvatar, "PUBLIC");
        UUID privateGroupId = createGroupAndGetId(user1Token, "CLB Khoa Học Kín", "Nhóm riêng tư", validAvatar, "PRIVATE");
        UUID suspendedGroupId = createGroupAndGetId(user1Token, "CLB Khoa Học Bị Đình Chỉ", "Sẽ bị suspended", validAvatar, "PUBLIC");
        UUID archivedGroupId = createGroupAndGetId(user1Token, "CLB Khoa Học Lưu Trữ", "Sẽ bị archived", validAvatar, "PUBLIC");

        // Đặt 1 nhóm SUSPENDED và 1 nhóm ARCHIVED
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", suspendedGroupId);
        jdbcTemplate.update("UPDATE groups SET status = 'ARCHIVED' WHERE id = ?", archivedGroupId);

        // user2 tham gia publicGroup (APPROVED) và gửi đơn privateGroup (PENDING)
        mockMvc.perform(post("/api/v1/groups/" + publicGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("APPROVED"))
                .andExpect(jsonPath("$.myRole").value("MEMBER"))
                .andExpect(jsonPath("$.memberCount").value(2));

        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"))
                .andExpect(jsonPath("$.myRole").value(nullValue()))
                .andExpect(jsonPath("$.memberCount").value(1));

        // Guest tìm ?q=Khoa Học&filter=all: chỉ thấy 2 nhóm ACTIVE (PUBLIC & PRIVATE), ẩn hoàn toàn SUSPENDED & ARCHIVED
        mockMvc.perform(get("/api/v1/groups")
                        .param("q", "Khoa Học")
                        .param("filter", "all"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].membershipStatus").value("NONE"))
                .andExpect(jsonPath("$.items[0].myRole").value(nullValue()));

        // Guest gọi filter=joined -> trả trang rỗng
        mockMvc.perform(get("/api/v1/groups").param("filter", "joined"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)))
                .andExpect(jsonPath("$.totalItems").value(0));

        // user2 gọi filter=joined -> chỉ trả nhóm APPROVED (publicGroup), không gồm nhóm PENDING / SUSPENDED / ARCHIVED
        mockMvc.perform(get("/api/v1/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .param("filter", "joined"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(publicGroupId.toString()))
                .andExpect(jsonPath("$.items[0].membershipStatus").value("APPROVED"))
                .andExpect(jsonPath("$.items[0].myRole").value("MEMBER"));

        // GET /groups/{id}: ARCHIVED -> 404; SUSPENDED -> 404 cho Guest/User khác nhưng OWNER xem được trạng thái SUSPENDED để kháng nghị
        mockMvc.perform(get("/api/v1/groups/" + archivedGroupId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/groups/" + suspendedGroupId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/groups/" + suspendedGroupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/groups/" + suspendedGroupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUSPENDED"))
                .andExpect(jsonPath("$.myRole").value("OWNER"));
    }

    // =========================================================================
    // 2. PATCH /groups/{id}: partial update, đổi PUBLIC -> PRIVATE evict cache postDetails, PRIVATE -> PUBLIC duyệt PENDING & chặn SUSPENDED
    // =========================================================================

    @Test
    void updateGroup_partialUpdatePrivacyTransitionsCacheEvictionAndSuspendedGuard() throws Exception {
        UUID groupId = createGroupAndGetId(
                user1Token,
                "CLB Đọc Sách",
                "Đọc sách mỗi ngày",
                ProfilePresets.GROUP_AVATARS.getFirst(),
                "PUBLIC"
        );

        // user2 vào nhóm làm MEMBER
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());

        // MEMBER không có quyền GROUP_INFO:UPDATE -> 403
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Tên trái phép"))))
                .andExpect(status().isForbidden());

        // user1 đăng 1 bài viết trong nhóm PUBLIC và user3 (người ngoài) đọc để nạp CACHE_POST_DETAILS
        UUID postId = createPostInGroup(user1Token, groupId, "Bài giới thiệu sách hay trong nhóm");
        mockMvc.perform(get("/api/v1/posts/" + postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.group.privacy").value("PUBLIC"));

        Cache postDetailsCache = cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS);
        assertThat(postDetailsCache).isNotNull();
        assertThat(postDetailsCache.get(postId)).isNotNull();

        // OWNER đổi PUBLIC -> PRIVATE + đổi tên + gỡ avatarUrl = null
        Map<String, Object> patchBody = new HashMap<>();
        patchBody.put("name", "CLB Đọc Sách Riêng Tư");
        patchBody.put("avatarUrl", null);
        patchBody.put("privacy", "PRIVATE");

        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(patchBody)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("CLB Đọc Sách Riêng Tư"))
                .andExpect(jsonPath("$.description").value("Đọc sách mỗi ngày"))
                .andExpect(jsonPath("$.avatarUrl").value(nullValue()))
                .andExpect(jsonPath("$.privacy").value("PRIVATE"));

        // Cache postDetails đã bị evict sau commit -> user3 (người ngoài) lập tức bị 403, tuyệt đối không đọc qua cache cũ
        assertThat(postDetailsCache.get(postId)).isNull();
        mockMvc.perform(get("/api/v1/posts/" + postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isForbidden());

        // user3 gửi đơn xin tham gia khi đang PRIVATE (PENDING), sau đó OWNER đổi lại PRIVATE -> PUBLIC -> tự duyệt PENDING
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));

        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("privacy", "PUBLIC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.privacy").value("PUBLIC"))
                .andExpect(jsonPath("$.memberCount").value(3));

        mockMvc.perform(get("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("APPROVED"))
                .andExpect(jsonPath("$.myRole").value("MEMBER"));

        // Khi nhóm bị SUSPENDED -> OWNER gọi PATCH nhận 403 FORBIDDEN
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", groupId);
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Sửa khi bị đình chỉ"))))
                .andExpect(status().isForbidden());
    }

    // =========================================================================
    // 3. Join, Approve, Remove & Tìm kiếm thành viên (2 GIN pg_trgm tách biệt)
    // =========================================================================

    @Test
    void joinApproveRemoveAndSearchMembers_layer3PermissionsAndTwoGinIndexes() throws Exception {
        UUID privateGroupId = createGroupAndGetId(
                user1Token,
                "CLB Lập Trình Kín",
                "Dành cho thành viên được duyệt",
                ProfilePresets.GROUP_AVATARS.get(2),
                "PRIVATE"
        );

        // user2 & user3 gửi đơn xin tham gia nhóm PRIVATE -> PENDING
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));

        // Gửi lặp -> 409 CONFLICT
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isConflict());

        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));

        // Người ngoài (user4) và người đang PENDING (user2) bị 403 khi xem APPROVED hoặc PENDING của nhóm PRIVATE
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token))
                        .param("status", "APPROVED"))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .param("status", "APPROVED"))
                .andExpect(status().isForbidden());

        // OWNER xem status=PENDING & tìm kiếm theo displayName ("Minh Khoa") và username ("user2")
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .param("status", "PENDING")
                        .param("q", "Minh Khoa"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].user.id").value(user3Id.toString()))
                .andExpect(jsonPath("$.items[0].user.username").value("user3"))
                .andExpect(jsonPath("$.items[0].user.displayName").value("Trần Minh Khoa"))
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].role").value("MEMBER"));

        // OWNER duyệt user2 (PENDING -> APPROVED) và từ chối đơn PENDING của user3
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/members/" + user2Id + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.id").value(user2Id.toString()))
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.role").value("MEMBER"));

        // Duyệt lại người đã APPROVED -> 404 (không còn đơn PENDING)
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/members/" + user2Id + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNotFound());

        // user2 (MEMBER) xem được danh sách APPROVED & tìm theo username ("user2"), nhưng bị 403 với status=PENDING
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .param("status", "APPROVED")
                        .param("q", "user2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].user.username").value("user2"));

        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .param("status", "PENDING"))
                .andExpect(status().isForbidden());

        // MEMBER không có quyền approve / remove -> 403
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/members/" + user3Id + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/groups/" + privateGroupId + "/members/" + user3Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isForbidden());

        // OWNER từ chối đơn PENDING của user3 (204) và gỡ MEMBER user2 (204); tự gỡ mình -> 400
        mockMvc.perform(delete("/api/v1/groups/" + privateGroupId + "/members/" + user3Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/v1/groups/" + privateGroupId + "/members/" + user2Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/v1/groups/" + privateGroupId + "/members/" + user1Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isBadRequest());

        // Khi nhóm bị SUSPENDED -> join, approve, remove trả 403; GET /members trả 404
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", privateGroupId);
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/members/" + user4Id + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/groups/" + privateGroupId + "/members/" + user4Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNotFound());
    }

    // =========================================================================
    // 4. POST /members (Mời bạn bè): ACCEPTED only, <= 50, chặn BLOCKED/MEMBER/SUSPENDED & Rate Limit 429
    // =========================================================================

    @Test
    void inviteMembers_friendsOnlyBatchLimit50AndRateLimit429() throws Exception {
        UUID groupId = createGroupAndGetId(
                user1Token,
                "CLB Bóng Đá",
                "Đá bóng cuối tuần",
                ProfilePresets.GROUP_AVATARS.get(3),
                "PRIVATE"
        );

        // user1 kết bạn ACCEPTED với user2 & user3; BLOCKED với user4
        saveFriendship(user1Id, user2Id, user1Id, "ACCEPTED");
        saveFriendship(user1Id, user3Id, user1Id, "ACCEPTED");
        saveFriendship(user1Id, user4Id, user1Id, "BLOCKED");

        // user3 gửi đơn PENDING trước -> khi OWNER mời user3 sẽ duyệt thẳng lên APPROVED
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));

        // OWNER mời bạn bè ACCEPTED (user2 & user3) -> 200 OK, memberCount = 3
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user2Id, user3Id)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(3));

        // MEMBER (user2) không có quyền GROUP_MEMBER:INVITE -> 403
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user1Id, user3Id)))))
                .andExpect(status().isForbidden());

        // Mời > 50 userId (51 UUID) -> 400 VALIDATION_ERROR
        List<UUID> fiftyOneIds = new ArrayList<>();
        for (int i = 0; i < 51; i++) {
            fiftyOneIds.add(UUID.randomUUID());
        }
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", fiftyOneIds))))
                .andExpect(status().isBadRequest());

        // Mời người bị BLOCKED (user4) hoặc chưa kết bạn -> 403
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user4Id)))))
                .andExpect(status().isForbidden());

        // Nhóm SUSPENDED -> 403
        UUID suspendedGroupId = createGroupAndGetId(user1Token, "CLB Tạm Đình Chỉ", null, null, "PUBLIC");
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", suspendedGroupId);
        mockMvc.perform(post("/api/v1/groups/" + suspendedGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user2Id)))))
                .andExpect(status().isForbidden());

        // Kiểm chứng Rate Limit 429 + header Retry-After khi gọi POST /groups/{id}/members vượt ngưỡng (10 lần/10 phút)
        clearCache(CacheConfig.CACHE_RATE_LIMIT);
        for (int i = 0; i < 10; i++) {
            mockMvc.perform(post("/api/v1/groups/" + groupId + "/members")
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user2Id)))))
                    .andExpect(status().isOk());
        }
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user2Id)))))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));
    }

    // =========================================================================
    // 5. DELETE /leave: chuyển OWNER cho thành viên APPROVED sớm nhất & ARCHIVED khi người cuối rời nhóm
    // =========================================================================

    @Test
    void leaveGroup_ownerHandoverEarliestMemberAndLastMemberArchivesGroup() throws Exception {
        UUID groupId = createGroupAndGetId(user1Token, "CLB Âm Nhạc", "Học đàn và hát", null, "PUBLIC");

        // user2 và user3 tham gia nhóm; thiết lập rõ joined_at để user2 sớm hơn user3
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk());

        jdbcTemplate.update(
                "UPDATE group_members SET joined_at = NOW() - INTERVAL '20 minutes' WHERE group_id = ? AND user_id = ?",
                groupId, user2Id
        );
        jdbcTemplate.update(
                "UPDATE group_members SET joined_at = NOW() - INTERVAL '5 minutes' WHERE group_id = ? AND user_id = ?",
                groupId, user3Id
        );

        // Chuyển nhóm sang PRIVATE và cho user4 gửi đơn PENDING (để xác minh dọn sạch PENDING khi ARCHIVED)
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("privacy", "PRIVATE"))))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));

        // OWNER (user1) rời nhóm -> tự chuyển role_code = 'OWNER' sang user2 (tham gia sớm nhất)
        mockMvc.perform(delete("/api/v1/groups/" + groupId + "/leave")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        String user2Role = jdbcTemplate.queryForObject(
                "SELECT role_code FROM group_members WHERE group_id = ? AND user_id = ?",
                String.class, groupId, user2Id
        );
        String user3Role = jdbcTemplate.queryForObject(
                "SELECT role_code FROM group_members WHERE group_id = ? AND user_id = ?",
                String.class, groupId, user3Id
        );
        assertThat(user2Role).isEqualTo("OWNER");
        assertThat(user3Role).isEqualTo("MEMBER");

        // user3 rời nhóm, sau đó thành viên APPROVED cuối cùng (user2) rời nhóm -> ARCHIVED + xóa đơn PENDING của user4
        mockMvc.perform(delete("/api/v1/groups/" + groupId + "/leave")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isNoContent());

        mockMvc.perform(delete("/api/v1/groups/" + groupId + "/leave")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNoContent());

        String groupStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM groups WHERE id = ?",
                String.class, groupId
        );
        Integer remainingMembers = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM group_members WHERE group_id = ?",
                Integer.class, groupId
        );
        assertThat(groupStatus).isEqualTo("ARCHIVED");
        assertThat(remainingMembers).isZero();

        // Nhóm ARCHIVED ẩn khỏi khám phá & chi tiết nhóm
        mockMvc.perform(get("/api/v1/groups/" + groupId))
                .andExpect(status().isNotFound());
    }

    // =========================================================================
    // 6. Chứng minh Phân quyền Lớp 3 không hard-code OWNER (thu hồi động trong group_role_permissions)
    // =========================================================================

    @Test
    void dynamicLayer3PermissionRevocation_provesNoHardcodedOwnerCheck() throws Exception {
        UUID groupId = createGroupAndGetId(user1Token, "CLB Thiên Văn", "Ngắm sao trời", null, "PUBLIC");

        // Thu hồi động GROUP_INFO:UPDATE của OWNER và evict cache groupRolePermissions
        jdbcTemplate.update(
                "DELETE FROM group_role_permissions WHERE role_code = 'OWNER' AND function_code = 'GROUP_INFO' AND command_code = 'UPDATE'"
        );
        groupPermissionService.evictAllGroupRolePermissions();

        try {
            // Dù là OWNER trong group_members, vẫn bị fail-closed 403 vì mất quyền trong bảng group_role_permissions
            mockMvc.perform(patch("/api/v1/groups/" + groupId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("name", "Đổi tên khi bị thu hồi quyền"))))
                    .andExpect(status().isForbidden());
        } finally {
            jdbcTemplate.update(
                    "INSERT INTO group_role_permissions (role_code, function_code, command_code) VALUES ('OWNER', 'GROUP_INFO', 'UPDATE') ON CONFLICT DO NOTHING"
            );
            groupPermissionService.evictAllGroupRolePermissions();
        }

        // Sau khi khôi phục quyền -> OWNER cập nhật lại thành công (200 OK)
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "CLB Thiên Văn Mới"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("CLB Thiên Văn Mới"));
    }

    // =========================================================================
    // 7. Bảng tin & tìm kiếm bài viết trong nhóm (PUBLIC, PRIVATE, SUSPENDED, BLOCKED 2 chiều, ProfanityMasker & rawBody)
    // =========================================================================

    @Test
    void groupPosts_publicPrivateSuspendedSearchBlockedAndProfanityMasking() throws Exception {
        UUID publicGroupId = createGroupAndGetId(user1Token, "CLB Nhiếp Ảnh", "Ảnh thiên nhiên", null, "PUBLIC");
        UUID privateGroupId = createGroupAndGetId(user1Token, "CLB Văn Học Kín", "Thơ văn nội bộ", null, "PRIVATE");

        // user2 & user3 tham gia nhóm PUBLIC; user2 vào nhóm PRIVATE (được duyệt); user3 gửi PENDING vào PRIVATE
        mockMvc.perform(post("/api/v1/groups/" + publicGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/groups/" + publicGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/members/" + user2Id + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk());

        // Đăng bài trong nhóm PUBLIC: 1 bài sạch, 1 bài có từ tục nặng (kiểm tra ProfanityMasker + rawBody),
        // 1 bài của user3 (sẽ bị user2 BLOCKED 2 chiều), 1 bài HELD_FOR_REVIEW, 1 bài HIDDEN
        UUID cleanPostId = createPostInGroup(user1Token, publicGroupId, "Chụp bình minh hồ Tây tuyệt đẹp");
        UUID profanePostId = createPostInGroup(user1Token, publicGroupId, "Bình minh quá đẹp nhưng gặp bọn đmm phá đám");
        UUID blockedAuthorPostId = createPostInGroup(user3Token, publicGroupId, "Chụp bình minh cùng bạn bè");
        UUID heldPostId = createPostInGroup(user1Token, publicGroupId, "Chụp bình minh đang chờ duyệt");
        UUID hiddenPostId = createPostInGroup(user1Token, publicGroupId, "Chụp bình minh đã bị ẩn");

        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW' WHERE id = ?", heldPostId);
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenPostId);

        // user2 chặn user3 -> ẩn bài của user3 với user2 (và ngược lại)
        saveFriendship(user2Id, user3Id, user2Id, "BLOCKED");
        clearCache(CacheConfig.CACHE_BLOCKED_USER_IDS);

        // Guest xem & tìm kiếm ?q=bình minh trên nhóm PUBLIC -> thấy 3 bài PUBLISHED (ẩn HELD_FOR_REVIEW & HIDDEN), body đã che ***, rawBody = null
        mockMvc.perform(get("/api/v1/groups/" + publicGroupId + "/posts")
                        .param("q", "bình minh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(3))
                .andExpect(jsonPath("$.items[?(@.id == '" + profanePostId + "')].body").value(org.hamcrest.Matchers.hasItem(containsString("***"))))
                .andExpect(jsonPath("$.items[?(@.id == '" + profanePostId + "')].rawBody").value(org.hamcrest.Matchers.hasItem(nullValue())));

        // Chính tác giả (user1) xem -> body che ***, nhưng rawBody giữ nguyên bản gốc chưa che
        mockMvc.perform(get("/api/v1/groups/" + publicGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .param("q", "phá đám"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(profanePostId.toString()))
                .andExpect(jsonPath("$.items[0].body").value(containsString("***")))
                .andExpect(jsonPath("$.items[0].rawBody").value("Bình minh quá đẹp nhưng gặp bọn đmm phá đám"));

        // user2 xem nhóm PUBLIC -> loại trừ bài của user3 (BLOCKED 2 chiều), chỉ còn 2 bài của user1
        mockMvc.perform(get("/api/v1/groups/" + publicGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .param("q", "bình minh"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[?(@.id == '" + blockedAuthorPostId + "')]").isEmpty())
                .andExpect(jsonPath("$.items[?(@.id == '" + cleanPostId + "')]").isNotEmpty());

        // Nhóm PRIVATE: tạo 1 bài; thành viên APPROVED (user2) xem & tìm ?q= được; Guest, người ngoài (user4) & PENDING (user3) -> 403
        UUID privatePostId = createPostInGroup(user1Token, privateGroupId, "Bài thơ mùa thu riêng tư");

        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .param("q", "mùa thu"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].id").value(privatePostId.toString()));

        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/posts"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isForbidden());

        // Nhóm SUSPENDED -> ẩn toàn bộ bài viết với Guest, MEMBER và OWNER (404) mà không ghi đè visibility_status của bài
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", publicGroupId);
        mockMvc.perform(get("/api/v1/groups/" + publicGroupId + "/posts"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/groups/" + publicGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/groups/" + publicGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNotFound());

        String postVisibility = jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM posts WHERE id = ?",
                String.class, cleanPostId
        );
        assertThat(postVisibility).isEqualTo("PUBLISHED");
    }

    // =========================================================================
    // 8. Strict Role Separation: MODERATOR & ADMIN nhận 403 trên mọi endpoint /api/v1/groups/**
    // =========================================================================

    @Test
    void strictRoleSeparation_moderatorAndAdminForbiddenOnAllGroupEndpoints() throws Exception {
        UUID groupId = createGroupAndGetId(user1Token, "CLB Cờ Vua", "Luyện tập cờ vua", null, "PUBLIC");

        List<Object[]> endpoints = List.of(
                new Object[]{HttpMethod.GET, "/api/v1/groups", null},
                new Object[]{HttpMethod.POST, "/api/v1/groups", "{\"name\":\"Test\",\"privacy\":\"PUBLIC\"}"},
                new Object[]{HttpMethod.GET, "/api/v1/groups/" + groupId, null},
                new Object[]{HttpMethod.PATCH, "/api/v1/groups/" + groupId, "{\"name\":\"Updated\"}"},
                new Object[]{HttpMethod.POST, "/api/v1/groups/" + groupId + "/join", null},
                new Object[]{HttpMethod.DELETE, "/api/v1/groups/" + groupId + "/leave", null},
                new Object[]{HttpMethod.GET, "/api/v1/groups/" + groupId + "/members", null},
                new Object[]{HttpMethod.POST, "/api/v1/groups/" + groupId + "/members", "{\"userIds\":[\"" + user2Id + "\"]}"},
                new Object[]{HttpMethod.POST, "/api/v1/groups/" + groupId + "/members/" + user2Id + "/approve", null},
                new Object[]{HttpMethod.DELETE, "/api/v1/groups/" + groupId + "/members/" + user2Id, null},
                new Object[]{HttpMethod.GET, "/api/v1/groups/" + groupId + "/posts", null}
        );

        for (Object[] ep : endpoints) {
            HttpMethod method = (HttpMethod) ep[0];
            String path = (String) ep[1];
            String body = (String) ep[2];

            mockMvc.perform(buildRequest(method, path, mod1Token, body))
                    .andExpect(status().isForbidden());
            mockMvc.perform(buildRequest(method, path, adminToken, body))
                    .andExpect(status().isForbidden());
        }

        // Guest gọi các endpoint yêu cầu đăng nhập -> 401 UNAUTHORIZED
        mockMvc.perform(post("/api/v1/groups")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Guest Group\",\"privacy\":\"PUBLIC\"}"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/v1/groups/" + groupId + "/members"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(delete("/api/v1/groups/" + groupId + "/leave"))
                .andExpect(status().isUnauthorized());
    }

    // =========================================================================
    // 9. End-to-end: Share bài nhóm PUBLIC -> đổi PRIVATE ẩn khung nhúng (sharedPost.available == false),
    //    no-op PATCH không ghi audit_logs thừa, và đổi PRIVATE -> PUBLIC không tự duyệt user SUSPENDED
    // =========================================================================

    @Test
    void updateGroup_sharedPostHiddenOnPublicToPrivate_noopSkipsAudit_privateToPublicSkipsSuspended() throws Exception {
        String validAvatar = ProfilePresets.GROUP_AVATARS.getFirst();
        UUID groupId = createGroupAndGetId(
                user1Token,
                "CLB Sáng Tạo Trẻ",
                "Chia sẻ ý tưởng học tập",
                validAvatar,
                "PUBLIC"
        );

        // user2 tham gia nhóm (APPROVED)
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());

        // user1 đăng bài trong nhóm PUBLIC; user3 (người ngoài) chia sẻ bài đó ra ngoài (sharedPostId)
        UUID groupPostId = createPostInGroup(user1Token, groupId, "Hướng dẫn làm mô hình núi lửa mini");
        MvcResult shareResult = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Bài thí nghiệm quá hay, chia sẻ cho mọi người",
                                "sharedPostId", groupPostId.toString()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.sharedPost.available").value(true))
                .andExpect(jsonPath("$.sharedPost.id").value(groupPostId.toString()))
                .andReturn();
        UUID sharePostId = UUID.fromString(
                objectMapper.readTree(shareResult.getResponse().getContentAsString()).get("id").asText()
        );

        // Nạp CACHE_POST_DETAILS cho cả bài gốc lẫn bài chia sẻ qua user4 (người ngoài)
        mockMvc.perform(get("/api/v1/posts/" + groupPostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/posts/" + sharePostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sharedPost.available").value(true));

        Cache postDetailsCache = cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS);
        assertThat(postDetailsCache).isNotNull();
        assertThat(postDetailsCache.get(groupPostId)).isNotNull();
        assertThat(postDetailsCache.get(sharePostId)).isNotNull();

        // Kiểm chứng no-op PATCH (JSON rỗng và giá trị y hệt hiện tại) KHÔNG cập nhật updatedAt và KHÔNG ghi GROUP_UPDATED
        OffsetDateTime updatedAtBefore = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM groups WHERE id = ?",
                OffsetDateTime.class, groupId
        );
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "name", "  CLB Sáng Tạo Trẻ  ",
                                "description", "Chia sẻ ý tưởng học tập",
                                "avatarUrl", validAvatar,
                                "privacy", "PUBLIC"
                        ))))
                .andExpect(status().isOk());

        OffsetDateTime updatedAtAfterNoop = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM groups WHERE id = ?",
                OffsetDateTime.class, groupId
        );
        Integer groupUpdatedAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'GROUP' AND entity_id = ? AND event_type = 'GROUP_UPDATED'",
                Integer.class, groupId
        );
        assertThat(updatedAtAfterNoop).isEqualTo(updatedAtBefore);
        assertThat(groupUpdatedAuditCount).isZero();

        // OWNER đổi nhóm PUBLIC -> PRIVATE -> evict CACHE_POST_DETAILS sau commit & ghi 1 GROUP_UPDATED
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("privacy", "PRIVATE"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.privacy").value("PRIVATE"));

        assertThat(postDetailsCache.get(groupPostId)).isNull();
        assertThat(postDetailsCache.get(sharePostId)).isNull();

        Integer auditCountAfterChange = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'GROUP' AND entity_id = ? AND event_type = 'GROUP_UPDATED'",
                Integer.class, groupId
        );
        assertThat(auditCountAfterChange).isEqualTo(1);

        // Người ngoài (user4, user3, Guest) lập tức thấy khung nhúng sharedPost.available == false trên GET /posts/{id} & Feed
        mockMvc.perform(get("/api/v1/posts/" + sharePostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sharedPost.available").value(false))
                .andExpect(jsonPath("$.sharedPost.body").value(nullValue()));

        mockMvc.perform(get("/api/v1/posts/" + sharePostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sharedPost.available").value(false));

        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.available")
                        .value(org.hamcrest.Matchers.hasItem(false)));

        // Thành viên APPROVED của nhóm (user2) vẫn xem được khung nhúng gốc
        mockMvc.perform(get("/api/v1/posts/" + sharePostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sharedPost.available").value(true));

        // user3 & user4 gửi đơn PENDING khi đang PRIVATE; khóa tài khoản user4 (SUSPENDED) trước khi đổi lại PUBLIC
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));
        mockMvc.perform(post("/api/v1/groups/" + groupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));

        jdbcTemplate.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", user4Id);

        // Đổi PRIVATE -> PUBLIC: tự duyệt user3 (ACTIVE) nhưng KHÔNG tự duyệt user4 (SUSPENDED), memberCount = 3
        mockMvc.perform(patch("/api/v1/groups/" + groupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("privacy", "PUBLIC"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.privacy").value("PUBLIC"))
                .andExpect(jsonPath("$.memberCount").value(3));

        String user3Status = jdbcTemplate.queryForObject(
                "SELECT status FROM group_members WHERE group_id = ? AND user_id = ?",
                String.class, groupId, user3Id
        );
        String user4Status = jdbcTemplate.queryForObject(
                "SELECT status FROM group_members WHERE group_id = ? AND user_id = ?",
                String.class, groupId, user4Id
        );
        assertThat(user3Status).isEqualTo("APPROVED");
        assertThat(user4Status).isEqualTo("PENDING");
    }

    // =========================================================================
    // 10. DELETE /leave: nhóm SUSPENDED (OWNER 403 / MEMBER 204), tự hủy PENDING (204),
    //     bàn giao OWNER bỏ qua SUSPENDED (độc lập với GROUP_INFO:UPDATE), memberCount lọc ACTIVE & ARCHIVED khi hết ACTIVE
    // =========================================================================

    @Test
    void leaveGroup_suspendedAndPendingCancel_ownerHandoverSkipsSuspendedAndMemberCountFiltersActive() throws Exception {
        // 10a. Tự hủy đơn PENDING bằng DELETE /leave -> 204
        UUID privateGroupId = createGroupAndGetId(user1Token, "CLB Vẽ Tranh Kín", "Nhóm kín", null, "PRIVATE");
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("PENDING"));

        mockMvc.perform(delete("/api/v1/groups/" + privateGroupId + "/leave")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/groups/" + privateGroupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.membershipStatus").value("NONE"))
                .andExpect(jsonPath("$.myRole").value(nullValue()));

        // 10b. DELETE /leave trên nhóm SUSPENDED: OWNER nhận 403 (kể cả khi thu hồi tạm GROUP_APPEAL:CREATE), MEMBER nhận 204
        UUID suspendedGroupId = createGroupAndGetId(user1Token, "CLB Bị Đình Chỉ", "Tạm khóa", null, "PUBLIC");
        mockMvc.perform(post("/api/v1/groups/" + suspendedGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());

        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", suspendedGroupId);

        mockMvc.perform(delete("/api/v1/groups/" + suspendedGroupId + "/leave")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());

        // Thu hồi tạm GROUP_APPEAL:CREATE -> OWNER vẫn bị chốt cứng 403 không thể rời nhóm SUSPENDED (G1)
        jdbcTemplate.update(
                "DELETE FROM group_role_permissions WHERE role_code = 'OWNER' AND function_code = 'GROUP_APPEAL' AND command_code = 'CREATE'"
        );
        groupPermissionService.evictAllGroupRolePermissions();
        try {
            mockMvc.perform(delete("/api/v1/groups/" + suspendedGroupId + "/leave")
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                    .andExpect(status().isForbidden());
        } finally {
            jdbcTemplate.update(
                    "INSERT INTO group_role_permissions (role_code, function_code, command_code) VALUES ('OWNER', 'GROUP_APPEAL', 'CREATE') ON CONFLICT DO NOTHING"
            );
            groupPermissionService.evictAllGroupRolePermissions();
        }

        mockMvc.perform(delete("/api/v1/groups/" + suspendedGroupId + "/leave")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isNoContent());

        Integer user2RemainingInSuspended = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM group_members WHERE group_id = ? AND user_id = ?",
                Integer.class, suspendedGroupId, user2Id
        );
        assertThat(user2RemainingInSuspended).isZero();

        // 10c. Bàn giao OWNER bỏ qua thành viên SUSPENDED (dù tham gia sớm nhất) & tách khỏi GROUP_INFO:UPDATE;
        //      memberCount khớp 100% với GET /members (không đếm tài khoản SUSPENDED)
        UUID handoverGroupId = createGroupAndGetId(user1Token, "CLB Robotics", "Lắp ráp robot", null, "PUBLIC");
        mockMvc.perform(post("/api/v1/groups/" + handoverGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/groups/" + handoverGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isOk());

        // user2 tham gia sớm hơn user3 nhưng bị SUSPENDED
        jdbcTemplate.update(
                "UPDATE group_members SET joined_at = NOW() - INTERVAL '30 minutes' WHERE group_id = ? AND user_id = ?",
                handoverGroupId, user2Id
        );
        jdbcTemplate.update(
                "UPDATE group_members SET joined_at = NOW() - INTERVAL '10 minutes' WHERE group_id = ? AND user_id = ?",
                handoverGroupId, user3Id
        );
        jdbcTemplate.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", user2Id);

        // Xác nhận memberCount trên chi tiết nhóm và danh sách khám phá đều = 2 (không đếm user2 SUSPENDED), khớp GET /members
        mockMvc.perform(get("/api/v1/groups/" + handoverGroupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.memberCount").value(2));

        mockMvc.perform(get("/api/v1/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .param("q", "Robotics"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].memberCount").value(2));

        mockMvc.perform(get("/api/v1/groups/" + handoverGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2));

        // Thu hồi tạm GROUP_INFO:UPDATE của OWNER -> khi OWNER (user1) rời đi vẫn bàn giao OWNER sang user3 (ACTIVE), bỏ qua user2 (SUSPENDED)
        jdbcTemplate.update(
                "DELETE FROM group_role_permissions WHERE role_code = 'OWNER' AND function_code = 'GROUP_INFO' AND command_code = 'UPDATE'"
        );
        groupPermissionService.evictAllGroupRolePermissions();
        try {
            mockMvc.perform(delete("/api/v1/groups/" + handoverGroupId + "/leave")
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                    .andExpect(status().isNoContent());
        } finally {
            jdbcTemplate.update(
                    "INSERT INTO group_role_permissions (role_code, function_code, command_code) VALUES ('OWNER', 'GROUP_INFO', 'UPDATE') ON CONFLICT DO NOTHING"
            );
            groupPermissionService.evictAllGroupRolePermissions();
        }

        String user2RoleAfter = jdbcTemplate.queryForObject(
                "SELECT role_code FROM group_members WHERE group_id = ? AND user_id = ?",
                String.class, handoverGroupId, user2Id
        );
        String user3RoleAfter = jdbcTemplate.queryForObject(
                "SELECT role_code FROM group_members WHERE group_id = ? AND user_id = ?",
                String.class, handoverGroupId, user3Id
        );
        assertThat(user2RoleAfter).isEqualTo("MEMBER");
        assertThat(user3RoleAfter).isEqualTo("OWNER");

        Integer transferAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'GROUP' AND entity_id = ? AND event_type = 'GROUP_OWNER_TRANSFERRED'",
                Integer.class, handoverGroupId
        );
        assertThat(transferAuditCount).isEqualTo(1);

        // Khi thành viên APPROVED đang ACTIVE cuối cùng (user3) rời đi (dù user2 SUSPENDED vẫn còn hàng trong group_members) -> ARCHIVED + audit_logs
        mockMvc.perform(delete("/api/v1/groups/" + handoverGroupId + "/leave")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user3Token)))
                .andExpect(status().isNoContent());

        String finalGroupStatus = jdbcTemplate.queryForObject(
                "SELECT status FROM groups WHERE id = ?",
                String.class, handoverGroupId
        );
        Integer archiveAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'GROUP' AND entity_id = ? AND event_type = 'GROUP_ARCHIVED'",
                Integer.class, handoverGroupId
        );
        assertThat(finalGroupStatus).isEqualTo("ARCHIVED");
        assertThat(archiveAuditCount).isEqualTo(1);
    }

    // =========================================================================
    // 11. Nhóm ARCHIVED chặn mọi thao tác ghi (403) & ẩn GET /posts (404); mời người lạ chưa kết bạn (403);
    //     thu hồi động quyền đọc nhóm kín (GROUP_POST:READ & GROUP_MEMBER:READ) -> fail-closed 403
    // =========================================================================

    @Test
    void archivedGroupGuards_inviteNonFriendStranger_andDynamicPrivateReadPermissionRevocation() throws Exception {
        // 11a. Nhóm ARCHIVED chặn PATCH, join, invite, approve, remove -> 403 và ẩn GET /posts -> 404
        UUID archivedGroupId = createGroupAndGetId(user1Token, "CLB Lịch Sử Cũ", "Sắp lưu trữ", null, "PUBLIC");
        createPostInGroup(user1Token, archivedGroupId, "Bài viết trước khi lưu trữ");
        saveFriendship(user1Id, user2Id, user1Id, "ACCEPTED");

        jdbcTemplate.update("UPDATE groups SET status = 'ARCHIVED' WHERE id = ?", archivedGroupId);

        mockMvc.perform(patch("/api/v1/groups/" + archivedGroupId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("name", "Sửa nhóm lưu trữ"))))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/groups/" + archivedGroupId + "/join")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/groups/" + archivedGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user2Id)))))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/groups/" + archivedGroupId + "/members/" + user3Id + "/approve")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete("/api/v1/groups/" + archivedGroupId + "/members/" + user2Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/groups/" + archivedGroupId + "/posts"))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/groups/" + archivedGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNotFound());

        // 11b. Mời người lạ chưa kết bạn (user4 không có bất kỳ bản ghi friendships nào, không phải BLOCKED) -> 403
        UUID privateGroupId = createGroupAndGetId(user1Token, "CLB Tiếng Anh Kín", "Luyện nói mỗi ngày", null, "PRIVATE");
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user4Id)))))
                .andExpect(status().isForbidden());

        // 11c. Thu hồi động quyền đọc nhóm kín (GROUP_POST:READ & GROUP_MEMBER:READ) của MEMBER -> fail-closed 403
        mockMvc.perform(post("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("userIds", List.of(user2Id)))))
                .andExpect(status().isOk());
        createPostInGroup(user1Token, privateGroupId, "Bài luyện từ vựng tuần 1");

        // Trước khi thu hồi: MEMBER (user2) đọc được cả bài viết và danh sách thành viên nhóm kín
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1));
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2));

        jdbcTemplate.update(
                "DELETE FROM group_role_permissions WHERE role_code = 'MEMBER' AND function_code = 'GROUP_POST' AND command_code = 'READ'"
        );
        jdbcTemplate.update(
                "DELETE FROM group_role_permissions WHERE role_code = 'MEMBER' AND function_code = 'GROUP_MEMBER' AND command_code = 'READ'"
        );
        groupPermissionService.evictAllGroupRolePermissions();

        try {
            mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/posts")
                            .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                            .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                    .andExpect(status().isForbidden());
        } finally {
            jdbcTemplate.update(
                    "INSERT INTO group_role_permissions (role_code, function_code, command_code) VALUES ('MEMBER', 'GROUP_POST', 'READ') ON CONFLICT DO NOTHING"
            );
            jdbcTemplate.update(
                    "INSERT INTO group_role_permissions (role_code, function_code, command_code) VALUES ('MEMBER', 'GROUP_MEMBER', 'READ') ON CONFLICT DO NOTHING"
            );
            groupPermissionService.evictAllGroupRolePermissions();
        }

        // Sau khi khôi phục quyền và evict cache -> MEMBER đọc lại bình thường (200 OK)
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1));
        mockMvc.perform(get("/api/v1/groups/" + privateGroupId + "/members")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2));

        // 11d. Defense-in-depth (G2): gọi trực tiếp PostService.getPostsForActiveGroup vẫn tự chặn ARCHIVED (404) & PRIVATE không đủ quyền (403)
        AuthenticatedUser nonMemberViewer = new AuthenticatedUser(
                user4Id,
                "user4",
                Role.USER.name(),
                UserStatus.ACTIVE.name(),
                OffsetDateTime.now(ZoneOffset.UTC).minusDays(2),
                "test-jti",
                java.time.Instant.now().plusSeconds(3600)
        );
        assertThatThrownBy(() -> postService.getPostsForActiveGroup(archivedGroupId, null, null, 1, 20))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> postService.getPostsForActiveGroup(privateGroupId, null, null, 1, 20))
                .isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> postService.getPostsForActiveGroup(privateGroupId, nonMemberViewer, null, 1, 20))
                .isInstanceOf(ForbiddenException.class);
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private UUID createGroupAndGetId(
            String token,
            String name,
            String description,
            String avatarUrl,
            String privacy
    ) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("name", name);
        if (description != null) {
            body.put("description", description);
        }
        if (avatarUrl != null) {
            body.put("avatarUrl", avatarUrl);
        }
        if (privacy != null) {
            body.put("privacy", privacy);
        }

        MvcResult result = mockMvc.perform(post("/api/v1/groups")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.membershipStatus").value("APPROVED"))
                .andExpect(jsonPath("$.myRole").value("OWNER"))
                .andExpect(jsonPath("$.memberCount").value(1))
                .andReturn();

        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(json.get("id").asText());
    }

    private UUID createPostInGroup(String token, UUID groupId, String bodyText) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", bodyText,
                                "groupId", groupId.toString()
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(json.get("id").asText());
    }

    private void saveFriendship(UUID a, UUID b, UUID requesterId, String status) {
        transactionTemplate.executeWithoutResult(tx -> {
            FriendshipId id = FriendshipId.of(a, b);
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            friendshipRepository.save(new FriendshipEntity(id, requesterId, status, now, now));
        });
        clearCache(CacheConfig.CACHE_FRIEND_IDS);
        clearCache(CacheConfig.CACHE_BLOCKED_USER_IDS);
    }

    private void createSocialUser(UUID id, String username, String email, String displayName, String status) {
        transactionTemplate.executeWithoutResult(tx -> {
            OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC).minusDays(3);
            UserEntity user = new UserEntity(
                    id,
                    username,
                    email,
                    passwordEncoder.encode("User1234!"),
                    createdAt
            );
            user.setStatus(status);
            userRepository.save(user);

            ProfileEntity profile = new ProfileEntity(user, displayName, createdAt);
            profile.setBio("Giới thiệu thử nghiệm không được nạp trong DTO Projection thành viên nhóm");
            profile.setInterests(List.of("READING", "SCIENCE"));
            profileRepository.save(profile);

            userRoleRepository.save(new UserRoleEntity(id, Role.USER.name(), null, createdAt));
        });
    }

    private MockHttpServletRequestBuilder buildRequest(
            HttpMethod method,
            String path,
            String bearerToken,
            String body
    ) {
        MockHttpServletRequestBuilder builder = request(method, path);
        if (bearerToken != null) {
            builder.header(HttpHeaders.AUTHORIZATION, bearer(bearerToken));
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

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private void cleanupDatabase() {
        jdbcTemplate.execute("DELETE FROM audit_logs");
        jdbcTemplate.execute("DELETE FROM appeals");
        jdbcTemplate.execute("DELETE FROM reports");
        jdbcTemplate.execute("DELETE FROM moderation_decisions");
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
    }

    private void clearCache(String cacheName) {
        Cache cache = cacheManager.getCache(cacheName);
        if (cache != null) {
            cache.clear();
        }
    }

    private void clearAllCaches() {
        for (String cacheName : cacheManager.getCacheNames()) {
            clearCache(cacheName);
        }
    }
}
