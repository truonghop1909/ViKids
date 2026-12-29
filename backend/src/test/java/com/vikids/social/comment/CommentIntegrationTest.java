package com.vikids.social.comment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.comment.controller.CommentController;
import com.vikids.social.common.enums.GroupMemberStatus;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupRoleCode;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.Role;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.group.entity.GroupMemberEntity;
import com.vikids.social.group.repository.GroupMemberRepository;
import com.vikids.social.group.repository.GroupRepository;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.moderation.entity.ModerationClaimEntity;
import com.vikids.social.moderation.repository.ModerationClaimRepository;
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
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class CommentIntegrationTest {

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
    private PasswordEncoder passwordEncoder;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private GroupMemberRepository groupMemberRepository;

    @Autowired
    private ModerationClaimRepository moderationClaimRepository;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private UUID user1Id;
    private UUID user2Id;
    private UUID mod1Id;
    private String user1Token;
    private String user2Token;
    private String mod1Token;
    private String adminToken;

    @BeforeEach
    void setUp() throws Exception {
        cleanupDatabase();
        clearAllCaches();
        devDataSeeder.seedDefaultAccounts();
        // Lùi created_at >24h để không chạm hạn mức tài khoản mới (<24h) trong các kịch bản tổng hợp
        jdbcTemplate.execute("UPDATE users SET created_at = NOW() - INTERVAL '48 hours'");

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        mod1Id = userRepository.findByUsernameIgnoreCase("mod1").orElseThrow().getId();

        user1Token = loginAndGetToken("user1", "User1234!");
        user2Token = loginAndGetToken("user2", "User1234!");
        mod1Token = loginAndGetToken("mod1", "Mod12345!");
        adminToken = loginAndGetToken("admin", "Admin123!");
    }

    @AfterEach
    void tearDown() {
        cleanupDatabase();
        clearAllCaches();
    }

    @Test
    void publishFirstCreationNestedTreeValidationAndPostCommentCountSync() throws Exception {
        UUID post1Id = createPostViaApi(user1Token, Map.of("body", "Bài viết 1 để bình luận"));
        UUID post2Id = createPostViaApi(user1Token, Map.of("body", "Bài viết 2 khác"));

        // Nạp bài 1 vào cache postDetails trước khi tạo bình luận (commentCount = 0)
        mockMvc.perform(get("/api/v1/posts/{postId}", post1Id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commentCount").value(0));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(post1Id)).isNotNull();

        // 1. Tạo bình luận gốc (depth = 0) -> 201 Created, Publish-First + ModerationJob + AuditLog + evict cache
        MvcResult rootRes = mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bình luận gốc cấp 0"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.postId").value(post1Id.toString()))
                .andExpect(jsonPath("$.parentId").value(nullValue()))
                .andExpect(jsonPath("$.depth").value(0))
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.reviewStatus").value("NOT_REQUIRED"))
                .andExpect(jsonPath("$.riskTier").value("UNKNOWN"))
                .andExpect(jsonPath("$.contentRevision").value(1))
                .andExpect(jsonPath("$.decisionVersion").value(1))
                .andExpect(jsonPath("$.author.username").value("user1"))
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.canAppeal").value(false))
                .andReturn();

        UUID rootId = UUID.fromString(objectMapper.readTree(rootRes.getResponse().getContentAsString()).get("id").asText());

        // Cache postDetails phải bị evict ngay sau commit và GET /posts/{postId} phản ánh commentCount = 1
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(post1Id)).isNull();
        mockMvc.perform(get("/api/v1/posts/{postId}", post1Id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commentCount").value(1));

        Integer jobCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_jobs WHERE entity_type = 'COMMENT' AND entity_id = ? AND status = 'QUEUED' AND content_revision = 1",
                Integer.class, rootId);
        assertThat(jobCount).isEqualTo(1);

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'COMMENT' AND entity_id = ? AND event_type = 'COMMENT_CREATED' AND after_visibility = 'PUBLISHED'",
                Integer.class, rootId);
        assertThat(auditCount).isEqualTo(1);

        // 2. Tạo chuỗi phản hồi đa cấp depth = 1, depth = 2
        UUID level1Id = createCommentViaApi(user2Token, post1Id, Map.of(
                "body", "Phản hồi cấp 1",
                "parentId", rootId.toString()
        ));
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Phản hồi cấp 2",
                                "parentId", level1Id.toString()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.parentId").value(level1Id.toString()))
                .andExpect(jsonPath("$.depth").value(2));

        mockMvc.perform(get("/api/v1/posts/{postId}", post1Id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commentCount").value(3));

        clearRateLimitCaches();

        // 3. Chặn body rỗng/chỉ khoảng trắng và > 2000 ký tự -> 400 VALIDATION_ERROR
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "a".repeat(2001)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 4. Chặn parentId thuộc bài viết khác -> 400 VALIDATION_ERROR
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Trả lời nhầm sang bài 2",
                                "parentId", rootId.toString()
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 5. Biên độ sâu: depth = 31 -> tạo reply depth = 32 hợp lệ (201); reply vào depth = 32 (depth = 33 > 32) -> 400
        UUID depth31Id = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO comments (id, post_id, parent_id, author_id, body, depth, content_revision, decision_version, visibility_status, review_status, risk_tier, created_at, updated_at)
                VALUES (?, ?, ?, ?, 'Bình luận ở cấp 31', 31, 1, 1, 'PUBLISHED', 'NOT_REQUIRED', 'UNKNOWN', NOW(), NOW())
                """,
                depth31Id, post1Id, rootId, user1Id
        );

        MvcResult depth32Res = mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Phản hồi đúng giới hạn cấp 32",
                                "parentId", depth31Id.toString()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.depth").value(32))
                .andReturn();
        UUID depth32Id = UUID.fromString(objectMapper.readTree(depth32Res.getResponse().getContentAsString()).get("id").asText());

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Vượt quá 32 cấp",
                                "parentId", depth32Id.toString()
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 6. Xóa mềm 1 bình luận -> commentCount giảm đúng và evict postDetails
        mockMvc.perform(delete("/api/v1/comments/{commentId}", level1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNoContent());

        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(post1Id)).isNull();
        // 3 comment đầu + depth31 + depth32 - 1 đã xóa = 4
        mockMvc.perform(get("/api/v1/posts/{postId}", post1Id))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commentCount").value(4));
    }

    @Test
    void idempotencyKeyReplayConflictDifferentPostInvalidFormatAndRateLimitSync() throws Exception {
        UUID post1Id = createPostViaApi(user1Token, Map.of("body", "Bài viết 1 idempotency"));
        UUID post2Id = createPostViaApi(user1Token, Map.of("body", "Bài viết 2 idempotency"));

        // 1. Key quá 64 ký tự hoặc không đúng định dạng UUID -> 400 VALIDATION_ERROR
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, "k".repeat(65))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Test key quá dài\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, "not-a-uuid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Test key sai định dạng\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        clearRateLimitCaches();

        // 2. Tạo lần đầu với Idempotency-Key hợp lệ -> 201 Created
        String idempotencyKey = UUID.randomUUID().toString();
        String payloadOrderA = "{\"body\":\"Bình luận idempotent đồng bộ RateLimitFilter\",\"parentId\":null}";
        String payloadOrderB = "{\"parentId\":null,\"body\":\"Bình luận idempotent đồng bộ RateLimitFilter\"}";

        MvcResult firstRes = mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadOrderA))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(CommentController.HEADER_IDEMPOTENCY_REPLAYED))
                .andReturn();

        String createdId = objectMapper.readTree(firstRes.getResponse().getContentAsString()).get("id").asText();

        // 3. Gửi lặp 3 lần cùng key + cùng postId + cùng payload (kể cả đổi thứ tự key JSON) -> 200 OK + Idempotency-Replayed: true
        // Đồng thời xác minh RateLimitFilter không chặn oan Lớp 2 (duplicateMaxRepeats=3)
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .header(CommentController.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(i % 2 == 0 ? payloadOrderB : payloadOrderA))
                    .andExpect(status().isOk())
                    .andExpect(header().string(CommentController.HEADER_IDEMPOTENCY_REPLAYED, "true"))
                    .andExpect(jsonPath("$.id").value(createdId));
        }

        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM comments WHERE author_id = ?", Integer.class, user1Id);
        assertThat(count).isEqualTo(1);

        clearRateLimitCaches();

        // 4. Trùng key + cùng postId nhưng khác payload -> 409 IDEMPOTENCY_CONFLICT
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post1Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Nội dung khác hoàn toàn\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_CONFLICT"));

        clearRateLimitCaches();

        // 5. Trùng key + cùng payload nhưng gửi sang postId khác -> 409 IDEMPOTENCY_CONFLICT
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", post2Id)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadOrderA))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void patchDeleteAndGroupOwnerDeleteViaGroupRolePermissions() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");

        UUID personalPostId = createPostViaApi(user1Token, Map.of("body", "Bài viết cá nhân"));
        UUID commentId = createCommentViaApi(user1Token, personalPostId, Map.of("body", "Bình luận bản 1"));

        // 1. Sửa khi PUBLISHED -> tăng content_revision = 2, giữ PUBLISHED, tạo job mới + audit_logs
        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Bình luận bản 2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contentRevision").value(2))
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.body").value("Bình luận bản 2"));

        Integer rev2Jobs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_jobs WHERE entity_type = 'COMMENT' AND entity_id = ? AND content_revision = 2 AND status = 'QUEUED'",
                Integer.class, commentId);
        assertThat(rev2Jobs).isEqualTo(1);

        // 2. Sửa khi PUBLISHED_FLAGGED -> giữ PUBLISHED_FLAGGED, tăng content_revision = 3
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'PUBLISHED_FLAGGED' WHERE id = ?", commentId);
        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Bình luận bản 3\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contentRevision").value(3))
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED_FLAGGED"));

        // 3. Người khác sửa bình luận -> 403 FORBIDDEN
        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Sửa hộ\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // 4. Cấm sửa (409) và cấm tác giả xóa (403) khi HELD_FOR_REVIEW hoặc HIDDEN; cấm sửa khi DELETED_BY_AUTHOR (409)
        for (String blockedStatus : List.of("HELD_FOR_REVIEW", "HIDDEN")) {
            jdbcTemplate.update("UPDATE comments SET visibility_status = ? WHERE id = ?", blockedStatus, commentId);

            mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Cố tình sửa\"}"))
                    .andExpect(status().isConflict());

            mockMvc.perform(delete("/api/v1/comments/{commentId}", commentId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));
        }

        jdbcTemplate.update("UPDATE comments SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", commentId);
        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Sửa bài đã xóa\"}"))
                .andExpect(status().isConflict());

        // 5. Trong Nhóm cộng đồng: OWNER (GROUP_POST:DELETE_ANY) ẩn bình luận vi phạm + xóa moderation_claims + audit_logs + evict cache;
        // MEMBER thường xóa bình luận của người khác bị 403 FORBIDDEN
        UUID groupId = createGroup("CLB Khoa học", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(groupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(groupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);
        addGroupMember(groupId, user3Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        UUID groupPostId = createPostViaApi(user2Token, Map.of(
                "body", "Bài viết trong CLB Khoa học",
                "groupId", groupId.toString()
        ));
        UUID memberCommentId = createCommentViaApi(user2Token, groupPostId, Map.of("body", "Bình luận vi phạm nội quy nhóm"));

        // Nạp postDetails cache & gắn moderation_claims đang mở cho bình luận
        mockMvc.perform(get("/api/v1/posts/{postId}", groupPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commentCount").value(1));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(groupPostId)).isNotNull();

        jdbcTemplate.update("UPDATE comments SET review_status = 'UNDER_REVIEW' WHERE id = ?", memberCommentId);
        moderationClaimRepository.save(new ModerationClaimEntity(
                "COMMENT",
                memberCommentId,
                1,
                mod1Id,
                "QUEUED",
                OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)
        ));

        // MEMBER user3 cố xóa bình luận của user2 -> 403 FORBIDDEN
        mockMvc.perform(delete("/api/v1/comments/{commentId}", memberCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // OWNER user1 (có GROUP_POST:DELETE_ANY) xóa bình luận của user2 -> 204 No Content
        mockMvc.perform(delete("/api/v1/comments/{commentId}", memberCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        String hiddenStatus = jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM comments WHERE id = ?", String.class, memberCommentId);
        String resolvedReview = jdbcTemplate.queryForObject(
                "SELECT review_status FROM comments WHERE id = ?", String.class, memberCommentId);
        assertThat(hiddenStatus).isEqualTo("HIDDEN");
        assertThat(resolvedReview).isEqualTo("RESOLVED");

        Integer remainingClaims = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'COMMENT' AND entity_id = ?",
                Integer.class, memberCommentId);
        assertThat(remainingClaims).isZero();

        Integer ownerAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'COMMENT' AND entity_id = ? AND event_type = 'GROUP_OWNER_COMMENT_HIDDEN' AND after_visibility = 'HIDDEN'",
                Integer.class, memberCommentId);
        assertThat(ownerAuditCount).isEqualTo(1);

        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(groupPostId)).isNull();
        mockMvc.perform(get("/api/v1/posts/{postId}", groupPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commentCount").value(0));

        // 6. Nhóm bị SUSPENDED -> chặn PATCH & DELETE (403 FORBIDDEN)
        UUID activeGroupCommentId = createCommentViaApi(user2Token, groupPostId, Map.of("body", "Bình luận trước khi đình chỉ nhóm"));
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", groupId);

        mockMvc.perform(patch("/api/v1/comments/{commentId}", activeGroupCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Cố sửa khi nhóm bị đình chỉ\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        mockMvc.perform(delete("/api/v1/comments/{commentId}", activeGroupCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @Test
    void readCommentsRbacPrivateSuspendedGroupsBlockedTwoWayProfanityMaskerAndStrictRoleSeparation() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");

        // 1. Bài công khai kèm ProfanityMasker + lọc trạng thái ẩn + lọc BLOCKED 2 chiều
        UUID publicPostId = createPostViaApi(user3Token, Map.of("body", "Bài viết công khai của user3"));
        UUID profaneCommentId = createCommentViaApi(user1Token, publicPostId, Map.of("body", "Cái đồ đm quá tệ luôn"));
        UUID normalUser2CommentId = createCommentViaApi(user2Token, publicPostId, Map.of("body", "Bình luận sạch của user2"));
        UUID heldCommentId = createCommentViaApi(user3Token, publicPostId, Map.of("body", "Bình luận đang HELD_FOR_REVIEW"));
        UUID hiddenCommentId = createCommentViaApi(user3Token, publicPostId, Map.of("body", "Bình luận đã HIDDEN"));
        UUID deletedCommentId = createCommentViaApi(user3Token, publicPostId, Map.of("body", "Bình luận đã DELETED"));

        jdbcTemplate.update("UPDATE comments SET visibility_status = 'HELD_FOR_REVIEW' WHERE id = ?", heldCommentId);
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenCommentId);
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", deletedCommentId);

        // Xác minh DB lưu nguyên văn bản gốc chưa che *** (RULE-A06)
        String dbRawBody = jdbcTemplate.queryForObject(
                "SELECT body FROM comments WHERE id = ?", String.class, profaneCommentId);
        assertThat(dbRawBody).isEqualTo("Cái đồ đm quá tệ luôn");

        // Guest xem bình luận: chỉ thấy 2 bình luận PUBLISHED, body đã che ***, canEdit = false, rawBody = null
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", publicPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].id").value(profaneCommentId.toString()))
                .andExpect(jsonPath("$.items[0].body").value("Cái đồ *** quá tệ luôn"))
                .andExpect(jsonPath("$.items[0].canEdit").value(false))
                .andExpect(jsonPath("$.items[0].rawBody").value(nullValue()))
                .andExpect(jsonPath("$.items[1].id").value(normalUser2CommentId.toString()));

        // Chính tác giả user1 xem: body đã che ***, canEdit = true, rawBody trả nguyên bản gốc chưa che
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].body").value("Cái đồ *** quá tệ luôn"))
                .andExpect(jsonPath("$.items[0].canEdit").value(true))
                .andExpect(jsonPath("$.items[0].rawBody").value("Cái đồ đm quá tệ luôn"))
                .andExpect(jsonPath("$.items[1].canEdit").value(false))
                .andExpect(jsonPath("$.items[1].rawBody").value(nullValue()));

        // user1 chặn user2 (BLOCKED 2 chiều): bình luận của user2 ẩn khỏi user1, bình luận của user1 ẩn khỏi user2
        insertFriendship(user1Id, user2Id, user1Id, "BLOCKED");
        clearAllCaches();

        mockMvc.perform(get("/api/v1/posts/{postId}/comments", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(profaneCommentId.toString()));

        mockMvc.perform(get("/api/v1/posts/{postId}/comments", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(normalUser2CommentId.toString()));

        // user2 không thể đọc hoặc bình luận vào bài của user1 (BLOCKED 2 chiều) -> 404
        UUID user1PostId = createPostViaApi(user1Token, Map.of("body", "Bài viết riêng của user1"));
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", user1PostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", user1PostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Bình luận bị chặn\"}"))
                .andExpect(status().isNotFound());

        // 2. Nhóm PRIVATE: Guest, người ngoài, thành viên PENDING -> 403; thành viên APPROVED -> đọc & bình luận bình thường
        UUID privateGroupId = createGroup("Nhóm Kín Toán Học", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(privateGroupId, user3Id, GroupRoleCode.MEMBER, GroupMemberStatus.PENDING);

        UUID privatePostId = createPostViaApi(user1Token, Map.of(
                "body", "Đề bài trong nhóm kín",
                "groupId", privateGroupId.toString()
        ));
        createCommentViaApi(user1Token, privatePostId, Map.of("body", "Gợi ý lời giải"));

        // Guest -> 403
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", privatePostId))
                .andExpect(status().isForbidden());
        // PENDING member (user3) -> 403 đọc & 403 bình luận
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Chưa được duyệt\"}"))
                .andExpect(status().isForbidden());

        // Duyệt user3 thành APPROVED -> đọc (200) & bình luận (201)
        jdbcTemplate.update(
                "UPDATE group_members SET status = 'APPROVED' WHERE group_id = ? AND user_id = ?",
                privateGroupId, user3Id
        );
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)));
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Cảm ơn gợi ý!\"}"))
                .andExpect(status().isCreated());

        // 3. Nhóm SUSPENDED -> ẩn khi đọc (404) & chặn tạo bình luận (403)
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", privateGroupId);
        clearAllCaches();
        mockMvc.perform(get("/api/v1/posts/{postId}/comments", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Bình luận nhóm bị đình chỉ\"}"))
                .andExpect(status().isForbidden());

        // 4. Strict Role Separation: MODERATOR & ADMIN gọi mọi API bình luận -> 403 FORBIDDEN (RULE-S01)
        for (String staffToken : List.of(mod1Token, adminToken)) {
            mockMvc.perform(get("/api/v1/posts/{postId}/comments", publicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Staff test\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(patch("/api/v1/comments/{commentId}", profaneCommentId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Staff edit\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/v1/comments/{commentId}", profaneCommentId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/comments/{commentId}/like", profaneCommentId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/v1/comments/{commentId}/like", profaneCommentId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void commentLikeUnlikeIdempotentAndRbac() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");

        UUID postId = createPostViaApi(user1Token, Map.of("body", "Bài viết để test like bình luận"));
        UUID commentId = createCommentViaApi(user1Token, postId, Map.of("body", "Bình luận hay quá"));

        // 1. Thả tim idempotent (bấm 2 lần vẫn likeCount = 1, likedByMe = true)
        mockMvc.perform(post("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.commentId").value(commentId.toString()))
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.likedByMe").value(true));

        mockMvc.perform(post("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.likedByMe").value(true));

        // 2. User2 thả tim -> likeCount = 2; kiểm tra batch load trong GET /posts/{postId}/comments
        mockMvc.perform(post("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(2))
                .andExpect(jsonPath("$.likedByMe").value(true));

        mockMvc.perform(get("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].likeCount").value(2))
                .andExpect(jsonPath("$.items[0].likedByMe").value(true));

        mockMvc.perform(get("/api/v1/posts/{postId}/comments", postId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].likeCount").value(2))
                .andExpect(jsonPath("$.items[0].likedByMe").value(false));

        // 3. Bỏ tim idempotent (bấm 2 lần vẫn likeCount = 1, likedByMe = false)
        mockMvc.perform(delete("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.likedByMe").value(false));

        mockMvc.perform(delete("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.likedByMe").value(false));

        // 4. Chặn 2 chiều BLOCKED -> không thể thả tim bình luận (404)
        insertFriendship(user1Id, user3Id, user1Id, "BLOCKED");
        clearAllCaches();
        mockMvc.perform(post("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isNotFound());

        // 5. Bình luận đã HIDDEN -> người khác 404, tác giả 403
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'HIDDEN' WHERE id = ?", commentId);
        mockMvc.perform(post("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/comments/{commentId}/like", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden());

        // 6. Bình luận thuộc bài nhóm PRIVATE: người ngoài nhóm thả tim -> 403
        UUID privateGroupId = createGroup("Nhóm Kín Like Test", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        UUID privatePostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài nhóm kín",
                "groupId", privateGroupId.toString()
        ));
        UUID privateCommentId = createCommentViaApi(user1Token, privatePostId, Map.of("body", "Bình luận nhóm kín"));

        mockMvc.perform(post("/api/v1/comments/{commentId}/like", privateCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isForbidden());
    }

    @Test
    void myModerationItemsAggregatesAllThreeTypesFiltersAndComputesCanAppeal() throws Exception {
        // Tạo nhóm & 2 loại hội thoại (DIRECT + GROUP) cho user1 và user2
        UUID groupId = createGroup("CLB Mỹ Thuật", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(groupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);

        UUID directConvId = createConversation("DIRECT", null, user1Id, List.of(user1Id, user2Id));
        UUID groupConvId = createConversation("GROUP", "Nhóm Bạn Thân", user1Id, List.of(user1Id, user2Id));

        // 1. Dữ liệu của user1:
        // - 1 bài PUBLISHED bình thường (KHÔNG xuất hiện trong bộ lọc mặc định)
        UUID normalPublishedPostId = createPostViaApi(user1Token, Map.of("body", "Bài sạch bình thường"));
        // - 1 bài trong nhóm ở trạng thái PUBLISHED_FLAGGED (có từ thô tục nặng để kiểm tra ProfanityMasker trên contentPreview)
        UUID flaggedGroupPostId = createPostViaApi(user1Token, Map.of(
                "body", "Caption bài nhóm có từ đm bị gắn cờ",
                "groupId", groupId.toString()
        ));
        // - 1 bình luận ở trạng thái HELD_FOR_REVIEW
        UUID heldCommentId = createCommentViaApi(user1Token, normalPublishedPostId, Map.of("body", "Bình luận đang bị tạm giữ"));
        // - 1 tin nhắn văn bản DIRECT ở trạng thái HIDDEN
        UUID hiddenDirectMsgId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO direct_messages (id, conversation_id, sender_id, media_id, body, visibility_status, review_status, risk_tier, created_at)
                VALUES (?, ?, ?, NULL, 'Tin nhắn 1-1 đã bị ẩn', 'HIDDEN', 'RESOLVED', 'HIGH', NOW() - INTERVAL '2 minutes')
                """,
                hiddenDirectMsgId, directConvId, user1Id
        );
        // - 1 tin nhắn ảnh không caption trong GROUP chat ở trạng thái HELD_FOR_REVIEW -> contentPreview = "[Hình ảnh]"
        UUID chatImageMediaId = createMedia(user1Id, "chat-group-image");
        UUID heldGroupImageMsgId = UUID.randomUUID();
        jdbcTemplate.update(
                """
                INSERT INTO direct_messages (id, conversation_id, sender_id, media_id, body, visibility_status, review_status, risk_tier, created_at)
                VALUES (?, ?, ?, ?, NULL, 'HELD_FOR_REVIEW', 'QUEUED', 'HIGH', NOW() - INTERVAL '1 minute')
                """,
                heldGroupImageMsgId, groupConvId, user1Id, chatImageMediaId
        );

        // Điều chỉnh mốc thời gian rõ ràng để kiểm tra ORDER BY created_at DESC, entity_id DESC
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'PUBLISHED_FLAGGED', review_status = 'QUEUED', risk_tier = 'HIGH', created_at = NOW() - INTERVAL '4 minutes' WHERE id = ?",
                flaggedGroupPostId
        );
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'HELD_FOR_REVIEW', review_status = 'QUEUED', risk_tier = 'CRITICAL', created_at = NOW() - INTERVAL '3 minutes' WHERE id = ?",
                heldCommentId
        );

        // 2. Dữ liệu của user2 (TUYỆT ĐỐI không được rò rỉ sang /me/moderation-items của user1)
        UUID user2HiddenPostId = createPostViaApi(user2Token, Map.of("body", "Bài ẩn của user2"));
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HIDDEN' WHERE id = ?", user2HiddenPostId);
        UUID user2HiddenCommentId = createCommentViaApi(user2Token, normalPublishedPostId, Map.of("body", "Bình luận ẩn của user2"));
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'HIDDEN' WHERE id = ?", user2HiddenCommentId);
        jdbcTemplate.update(
                """
                INSERT INTO direct_messages (id, conversation_id, sender_id, media_id, body, visibility_status, review_status, risk_tier, created_at)
                VALUES (?, ?, ?, NULL, 'Tin ẩn của user2', 'HIDDEN', 'NOT_REQUIRED', 'CRITICAL', NOW())
                """,
                UUID.randomUUID(), directConvId, user2Id
        );

        // 3. Gọi mặc định GET /api/v1/me/moderation-items -> đúng 4 mục của user1 theo thứ tự mới nhất trước
        MvcResult defaultRes = mockMvc.perform(get("/api/v1/me/moderation-items")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalItems").value(4))
                .andExpect(jsonPath("$.totalPages").value(1))
                .andExpect(jsonPath("$.hasNext").value(false))
                .andExpect(jsonPath("$.items", hasSize(4)))
                // Mục 0 (mới nhất, -1m): DIRECT_MESSAGE ảnh trong GROUP chat -> "[Hình ảnh]", canAppeal = true
                .andExpect(jsonPath("$.items[0].entityType").value("DIRECT_MESSAGE"))
                .andExpect(jsonPath("$.items[0].entityId").value(heldGroupImageMsgId.toString()))
                .andExpect(jsonPath("$.items[0].conversationId").value(groupConvId.toString()))
                .andExpect(jsonPath("$.items[0].postId").value(nullValue()))
                .andExpect(jsonPath("$.items[0].groupId").value(nullValue()))
                .andExpect(jsonPath("$.items[0].contentPreview").value("[Hình ảnh]"))
                .andExpect(jsonPath("$.items[0].visibilityStatus").value("HELD_FOR_REVIEW"))
                .andExpect(jsonPath("$.items[0].canAppeal").value(true))
                // Mục 1 (-2m): DIRECT_MESSAGE văn bản 1-1 HIDDEN -> canAppeal = true
                .andExpect(jsonPath("$.items[1].entityType").value("DIRECT_MESSAGE"))
                .andExpect(jsonPath("$.items[1].entityId").value(hiddenDirectMsgId.toString()))
                .andExpect(jsonPath("$.items[1].conversationId").value(directConvId.toString()))
                .andExpect(jsonPath("$.items[1].contentPreview").value("Tin nhắn 1-1 đã bị ẩn"))
                .andExpect(jsonPath("$.items[1].visibilityStatus").value("HIDDEN"))
                .andExpect(jsonPath("$.items[1].canAppeal").value(true))
                // Mục 2 (-3m): COMMENT HELD_FOR_REVIEW -> có postId, canAppeal = true
                .andExpect(jsonPath("$.items[2].entityType").value("COMMENT"))
                .andExpect(jsonPath("$.items[2].entityId").value(heldCommentId.toString()))
                .andExpect(jsonPath("$.items[2].postId").value(normalPublishedPostId.toString()))
                .andExpect(jsonPath("$.items[2].groupId").value(nullValue()))
                .andExpect(jsonPath("$.items[2].conversationId").value(nullValue()))
                .andExpect(jsonPath("$.items[2].visibilityStatus").value("HELD_FOR_REVIEW"))
                .andExpect(jsonPath("$.items[2].canAppeal").value(true))
                // Mục 3 (-4m): POST trong nhóm PUBLISHED_FLAGGED -> có groupId, contentPreview qua ProfanityMasker, canAppeal = false
                .andExpect(jsonPath("$.items[3].entityType").value("POST"))
                .andExpect(jsonPath("$.items[3].entityId").value(flaggedGroupPostId.toString()))
                .andExpect(jsonPath("$.items[3].groupId").value(groupId.toString()))
                .andExpect(jsonPath("$.items[3].postId").value(nullValue()))
                .andExpect(jsonPath("$.items[3].conversationId").value(nullValue()))
                .andExpect(jsonPath("$.items[3].contentPreview").value("Caption bài nhóm có từ *** bị gắn cờ"))
                .andExpect(jsonPath("$.items[3].visibilityStatus").value("PUBLISHED_FLAGGED"))
                .andExpect(jsonPath("$.items[3].canAppeal").value(false))
                .andReturn();

        JsonNode defaultItems = objectMapper.readTree(defaultRes.getResponse().getContentAsString()).get("items");
        List<String> returnedEntityIds = new java.util.ArrayList<>();
        for (JsonNode item : defaultItems) {
            returnedEntityIds.add(item.get("entityId").asText());
        }
        assertThat(returnedEntityIds).doesNotContain(
                normalPublishedPostId.toString(),
                user2HiddenPostId.toString(),
                user2HiddenCommentId.toString()
        );

        // 4. Phân trang page=1&size=2 và page=2&size=2
        mockMvc.perform(get("/api/v1/me/moderation-items?page=1&size=2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.totalItems").value(4))
                .andExpect(jsonPath("$.totalPages").value(2))
                .andExpect(jsonPath("$.hasNext").value(true));

        mockMvc.perform(get("/api/v1/me/moderation-items?page=2&size=2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.hasNext").value(false));

        // 5. Lọc theo visibilityStatus=HIDDEN & validate giá trị lạ -> 400 VALIDATION_ERROR
        mockMvc.perform(get("/api/v1/me/moderation-items?visibilityStatus=HIDDEN")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items[0].entityId").value(hiddenDirectMsgId.toString()));

        mockMvc.perform(get("/api/v1/me/moderation-items?visibilityStatus=INVALID")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 6. Chèn appeal OPEN cho COMMENT & DIRECT_MESSAGE -> canAppeal chuyển sang false
        jdbcTemplate.update(
                """
                INSERT INTO appeals (id, entity_type, entity_id, content_revision, appealed_decision_version, author_id, reason, status, created_at)
                VALUES (?, 'COMMENT', ?, 1, 1, ?, 'Xin xem xét lại bình luận', 'OPEN', NOW())
                """,
                UUID.randomUUID(), heldCommentId, user1Id
        );
        jdbcTemplate.update(
                """
                INSERT INTO appeals (id, entity_type, entity_id, content_revision, appealed_decision_version, author_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, 1, ?, 'Xin xem xét lại tin nhắn', 'OPEN', NOW())
                """,
                UUID.randomUUID(), hiddenDirectMsgId, user1Id
        );

        MvcResult afterAppealRes = mockMvc.perform(get("/api/v1/me/moderation-items")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode itemsAfter = objectMapper.readTree(afterAppealRes.getResponse().getContentAsString()).get("items");
        Map<String, Boolean> canAppealByEntityId = new HashMap<>();
        for (JsonNode item : itemsAfter) {
            canAppealByEntityId.put(item.get("entityId").asText(), item.get("canAppeal").asBoolean());
        }
        assertThat(canAppealByEntityId.get(heldCommentId.toString())).isFalse();
        assertThat(canAppealByEntityId.get(hiddenDirectMsgId.toString())).isFalse();
        assertThat(canAppealByEntityId.get(heldGroupImageMsgId.toString())).isTrue();
        assertThat(canAppealByEntityId.get(flaggedGroupPostId.toString())).isFalse();

        // 7. RBAC: Guest -> 401; MODERATOR & ADMIN -> 403
        mockMvc.perform(get("/api/v1/me/moderation-items"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/me/moderation-items")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + mod1Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        mockMvc.perform(get("/api/v1/me/moderation-items")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @Test
    void myModerationItemsCanAppealDecisionVersionGroupOwnerMultiFilterAndPreviews() throws Exception {
        // 1. Thiết lập nhóm PUBLIC (user2 = OWNER, user1 = MEMBER) để test ẩn theo nội quy nhóm
        UUID groupId = createGroup("CLB Đọc Sách", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user2Id);
        addGroupMember(groupId, user2Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(groupId, user1Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        UUID basePostId = createPostViaApi(user1Token, Map.of("body", "Bài nền công khai"));
        UUID groupPostForCommentId = createPostViaApi(user2Token, Map.of(
                "body", "Bài viết trong CLB Đọc Sách",
                "groupId", groupId.toString()
        ));

        // 2. Appeal RESOLVED + outcome='REJECTED' cùng (content_revision=1, decision_version=1) -> canAppeal = false
        String rejectedReplayKey = UUID.randomUUID().toString();
        String rejectedPayload = "{\"body\":\"Bình luận bị từ chối kháng nghị\"}";
        MvcResult rejectedRes = mockMvc.perform(post("/api/v1/posts/{postId}/comments", basePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, rejectedReplayKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rejectedPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID rejectedAppealCommentId = UUID.fromString(
                objectMapper.readTree(rejectedRes.getResponse().getContentAsString()).get("id").asText()
        );
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', content_revision = 1, decision_version = 1 WHERE id = ?",
                rejectedAppealCommentId
        );
        jdbcTemplate.update(
                """
                INSERT INTO appeals (id, entity_type, entity_id, content_revision, appealed_decision_version, author_id, reason, status, outcome, resolution_reason, resolved_by, resolved_at, created_at)
                VALUES (?, 'COMMENT', ?, 1, 1, ?, 'Xin xem lại lần 1', 'RESOLVED', 'REJECTED', 'Giữ nguyên quyết định ẩn', ?, NOW(), NOW() - INTERVAL '5 minutes')
                """,
                UUID.randomUUID(), rejectedAppealCommentId, user1Id, mod1Id
        );

        // 3. Appeal cũ RESOLVED (UPHELD) ở decision_version=1, sau đó bị ẩn lại ở decision_version=2 -> canAppeal = true
        String reHiddenReplayKey = UUID.randomUUID().toString();
        String reHiddenPayload = "{\"body\":\"Bình luận từng được khôi phục rồi bị ẩn lại\"}";
        MvcResult reHiddenRes = mockMvc.perform(post("/api/v1/posts/{postId}/comments", basePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, reHiddenReplayKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reHiddenPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID reHiddenCommentId = UUID.fromString(
                objectMapper.readTree(reHiddenRes.getResponse().getContentAsString()).get("id").asText()
        );
        jdbcTemplate.update(
                """
                INSERT INTO appeals (id, entity_type, entity_id, content_revision, appealed_decision_version, author_id, reason, status, outcome, resolution_reason, resolved_by, resolved_at, created_at)
                VALUES (?, 'COMMENT', ?, 1, 1, ?, 'Đơn cũ được chấp nhận', 'RESOLVED', 'UPHELD', 'Khôi phục bình luận', ?, NOW() - INTERVAL '10 minutes', NOW() - INTERVAL '15 minutes')
                """,
                UUID.randomUUID(), reHiddenCommentId, user1Id, mod1Id
        );
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', content_revision = 1, decision_version = 2 WHERE id = ?",
                reHiddenCommentId
        );

        clearRateLimitCaches();

        // 4. Bài viết và bình luận bị Chủ nhóm ẩn (GROUP_OWNER_POST_HIDDEN / GROUP_OWNER_COMMENT_HIDDEN) -> canAppeal = false
        UUID ownerHiddenPostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài viết vi phạm nội quy CLB",
                "groupId", groupId.toString()
        ));
        String ownerHiddenCommentReplayKey = UUID.randomUUID().toString();
        String ownerHiddenCommentPayload = "{\"body\":\"Bình luận vi phạm nội quy CLB\"}";
        MvcResult ownerHiddenCommentRes = mockMvc.perform(post("/api/v1/posts/{postId}/comments", groupPostForCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, ownerHiddenCommentReplayKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ownerHiddenCommentPayload))
                .andExpect(status().isCreated())
                .andReturn();
        UUID ownerHiddenCommentId = UUID.fromString(
                objectMapper.readTree(ownerHiddenCommentRes.getResponse().getContentAsString()).get("id").asText()
        );

        mockMvc.perform(delete("/api/v1/posts/{postId}", ownerHiddenPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/comments/{commentId}", ownerHiddenCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNoContent());

        // Kiểm tra thêm tính nhất quán canAppeal trong CommentService.loadAndAssembleSingleComment (qua Idempotency replay)
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", basePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, rejectedReplayKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(rejectedPayload))
                .andExpect(status().isOk())
                .andExpect(header().string(CommentController.HEADER_IDEMPOTENCY_REPLAYED, "true"))
                .andExpect(jsonPath("$.canAppeal").value(false));

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", basePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, reHiddenReplayKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(reHiddenPayload))
                .andExpect(status().isOk())
                .andExpect(header().string(CommentController.HEADER_IDEMPOTENCY_REPLAYED, "true"))
                .andExpect(jsonPath("$.canAppeal").value(true));

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", groupPostForCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(CommentController.HEADER_IDEMPOTENCY_KEY, ownerHiddenCommentReplayKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(ownerHiddenCommentPayload))
                .andExpect(status().isOk())
                .andExpect(header().string(CommentController.HEADER_IDEMPOTENCY_REPLAYED, "true"))
                .andExpect(jsonPath("$.canAppeal").value(false));

        clearRateLimitCaches();

        // 5. Bài POST chỉ có ảnh -> "[Hình ảnh]", bài POST chỉ chia sẻ -> "[Bài viết chia sẻ]",
        //    nội dung > 200 ký tự chứa từ thô tục nặng ở đầu và ngay ranh giới cắt -> che *** trước khi cắt "..." (<= 200)
        UUID imageOnlyMediaId = createMedia(user1Id, "post-image-only-preview");
        UUID imageOnlyPostId = createPostViaApi(user1Token, Map.of(
                "mediaIds", List.of(imageOnlyMediaId.toString())
        ));
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW', review_status = 'QUEUED', risk_tier = 'HIGH' WHERE id = ?",
                imageOnlyPostId
        );

        UUID originalPostByUser2 = createPostViaApi(user2Token, Map.of("body", "Bài gốc công khai để chia sẻ"));
        UUID shareOnlyPostId = createPostViaApi(user1Token, Map.of(
                "sharedPostId", originalPostByUser2.toString()
        ));
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'HIDDEN', review_status = 'RESOLVED', risk_tier = 'HIGH' WHERE id = ?",
                shareOnlyPostId
        );

        // Từ "motherfucker" đặt cắt ngang vị trí 197 trên chuỗi gốc: chỉ khi che *** TRƯỚC khi cắt mới không lộ "motherf"
        String longProfaneBody = "Nội dung dài có từ đm ở đầu " + "a".repeat(162) + " motherfucker " + "b".repeat(30);
        UUID longProfanePostId = createPostViaApi(user1Token, Map.of("body", longProfaneBody));
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'PUBLISHED_FLAGGED', review_status = 'QUEUED', risk_tier = 'HIGH' WHERE id = ?",
                longProfanePostId
        );

        // 6. Kiểm tra GET /api/v1/me/moderation-items (mặc định gồm cả 7 mục trên)
        MvcResult allRes = mockMvc.perform(get("/api/v1/me/moderation-items?size=20")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(7))
                .andReturn();

        JsonNode allItems = objectMapper.readTree(allRes.getResponse().getContentAsString()).get("items");
        Map<String, JsonNode> itemById = new HashMap<>();
        for (JsonNode item : allItems) {
            itemById.put(item.get("entityId").asText(), item);
        }

        // Kiểm tra canAppeal theo uq_appeals_entity_decision & nội quy nhóm
        assertThat(itemById.get(rejectedAppealCommentId.toString()).get("canAppeal").asBoolean()).isFalse();
        assertThat(itemById.get(reHiddenCommentId.toString()).get("canAppeal").asBoolean()).isTrue();
        assertThat(itemById.get(ownerHiddenPostId.toString()).get("canAppeal").asBoolean()).isFalse();
        assertThat(itemById.get(ownerHiddenCommentId.toString()).get("canAppeal").asBoolean()).isFalse();
        assertThat(itemById.get(imageOnlyPostId.toString()).get("canAppeal").asBoolean()).isTrue();
        assertThat(itemById.get(shareOnlyPostId.toString()).get("canAppeal").asBoolean()).isTrue();
        assertThat(itemById.get(longProfanePostId.toString()).get("canAppeal").asBoolean()).isFalse();

        // Kiểm tra contentPreview
        assertThat(itemById.get(imageOnlyPostId.toString()).get("contentPreview").asText()).isEqualTo("[Hình ảnh]");
        assertThat(itemById.get(shareOnlyPostId.toString()).get("contentPreview").asText()).isEqualTo("[Bài viết chia sẻ]");

        String longPreview = itemById.get(longProfanePostId.toString()).get("contentPreview").asText();
        assertThat(longPreview.length()).isLessThanOrEqualTo(200);
        assertThat(longPreview).endsWith("...");
        assertThat(longPreview).startsWith("Nội dung dài có từ *** ở đầu ");
        assertThat(longPreview).contains(" *** ");
        assertThat(longPreview.toLowerCase()).doesNotContain("đm");
        assertThat(longPreview.toLowerCase()).doesNotContain("motherf");

        // 7. Lọc nhiều trạng thái (?visibilityStatus=HELD_FOR_REVIEW,HIDDEN) -> chỉ 6 mục (loại longProfanePostId đang PUBLISHED_FLAGGED)
        MvcResult multiFilterRes = mockMvc.perform(get("/api/v1/me/moderation-items?visibilityStatus=HELD_FOR_REVIEW,HIDDEN&size=20")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(6))
                .andReturn();

        JsonNode multiItems = objectMapper.readTree(multiFilterRes.getResponse().getContentAsString()).get("items");
        List<String> filteredIds = new java.util.ArrayList<>();
        for (JsonNode item : multiItems) {
            filteredIds.add(item.get("entityId").asText());
            assertThat(item.get("visibilityStatus").asText()).isIn("HELD_FOR_REVIEW", "HIDDEN");
        }
        assertThat(filteredIds).containsExactlyInAnyOrder(
                rejectedAppealCommentId.toString(),
                reHiddenCommentId.toString(),
                ownerHiddenPostId.toString(),
                ownerHiddenCommentId.toString(),
                imageOnlyPostId.toString(),
                shareOnlyPostId.toString()
        );
        assertThat(filteredIds).doesNotContain(longProfanePostId.toString());

        // 8. Tham số lỗi dấu phẩy (?visibilityStatus=, và ?visibilityStatus=HIDDEN,) -> nhất quán 400 VALIDATION_ERROR
        mockMvc.perform(get("/api/v1/me/moderation-items?visibilityStatus=,")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(get("/api/v1/me/moderation-items?visibilityStatus=HIDDEN,")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));
    }

    @Test
    void parentCommentOracleGroupDeleteLeakAndNonInteractablePostCanEdit() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");
        UUID user4Id = createUser("user4", "user4@vikids.local", "User1234!", Role.USER);
        String user4Token = loginAndGetToken("user4", "User1234!");

        UUID publicPostId = createPostViaApi(user1Token, Map.of("body", "Bài công khai kiểm tra parentId"));
        UUID hiddenParentId = createCommentViaApi(user2Token, publicPostId, Map.of("body", "Bình luận sẽ bị HIDDEN"));
        UUID heldParentId = createCommentViaApi(user2Token, publicPostId, Map.of("body", "Bình luận sẽ bị HELD_FOR_REVIEW"));
        UUID deletedParentId = createCommentViaApi(user2Token, publicPostId, Map.of("body", "Bình luận sẽ bị DELETED"));
        UUID normalUser2ParentId = createCommentViaApi(user2Token, publicPostId, Map.of("body", "Bình luận của user2"));
        UUID user3ParentId = createCommentViaApi(user3Token, publicPostId, Map.of("body", "Bình luận của user3 sắp bị khóa"));

        jdbcTemplate.update("UPDATE comments SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenParentId);
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'HELD_FOR_REVIEW' WHERE id = ?", heldParentId);
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'DELETED_BY_AUTHOR' WHERE id = ?", deletedParentId);

        clearRateLimitCaches();

        // 1. Phản hồi vào parentId đang HIDDEN / HELD_FOR_REVIEW: tác giả parent -> 403, người khác -> 404
        for (UUID restrictedParentId : List.of(hiddenParentId, heldParentId)) {
            mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "body", "Tác giả phản hồi vào bình luận đang ẩn",
                                    "parentId", restrictedParentId.toString()
                            ))))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));

            mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "body", "Người khác phản hồi vào bình luận đang ẩn",
                                    "parentId", restrictedParentId.toString()
                            ))))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));
        }

        // 2. Phản hồi vào parentId DELETED_BY_AUTHOR -> 404 (cả tác giả lẫn người khác)
        for (String token : List.of(user2Token, user1Token)) {
            mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "body", "Phản hồi bình luận đã xóa",
                                    "parentId", deletedParentId.toString()
                            ))))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.error").value("NOT_FOUND"));
        }

        // 3. Tác giả parent bị SUSPENDED hoặc BLOCKED 2 chiều -> 404
        jdbcTemplate.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", user3Id);
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Phản hồi tài khoản bị khóa",
                                "parentId", user3ParentId.toString()
                        ))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        insertFriendship(user4Id, user2Id, user4Id, "BLOCKED");
        clearAllCaches();
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user4Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Phản hồi người bị chặn 2 chiều",
                                "parentId", normalUser2ParentId.toString()
                        ))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        clearRateLimitCaches();

        // 4. Chặn existence oracle: parentId thuộc nhóm PRIVATE ngoài quyền hoặc bình luận HIDDEN ở bài khác -> 404 (KHÔNG lộ 400)
        UUID privateGroupId = createGroup("Nhóm Kín Bảo Mật", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        UUID privateGroupPostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài trong nhóm kín",
                "groupId", privateGroupId.toString()
        ));
        UUID privateGroupCommentId = createCommentViaApi(user1Token, privateGroupPostId, Map.of(
                "body", "Bình luận kín không được lộ"
        ));

        UUID otherPublicPostId = createPostViaApi(user1Token, Map.of("body", "Bài công khai khác"));
        UUID hiddenOtherPostCommentId = createCommentViaApi(user1Token, otherPublicPostId, Map.of(
                "body", "Bình luận HIDDEN của bài viết khác"
        ));
        jdbcTemplate.update("UPDATE comments SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenOtherPostCommentId);

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử dò parentId nhóm kín",
                                "parentId", privateGroupCommentId.toString()
                        ))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        mockMvc.perform(post("/api/v1/posts/{postId}/comments", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử dò parentId HIDDEN của bài khác",
                                "parentId", hiddenOtherPostCommentId.toString()
                        ))))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("NOT_FOUND"));

        // 5. Người ngoài nhóm gọi DELETE bình luận trong nhóm PRIVATE đang SUSPENDED -> 403 thông báo chung, không lộ trạng thái đình chỉ
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", privateGroupId);
        clearAllCaches();

        MvcResult outsiderDeleteRes = mockMvc.perform(delete("/api/v1/comments/{commentId}", privateGroupCommentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Bạn không có quyền xóa bình luận này"))
                .andReturn();
        String outsiderMsg = objectMapper.readTree(outsiderDeleteRes.getResponse().getContentAsString()).get("message").asText();
        assertThat(outsiderMsg.toLowerCase()).doesNotContain("không hoạt động");
        assertThat(outsiderMsg.toLowerCase()).doesNotContain("đình chỉ");

        // 6. Chủ bài viết xem GET /posts/{postId}/comments khi bài viết HELD_FOR_REVIEW hoặc HIDDEN -> canEdit = false, rawBody = null
        UUID ownerCommentOnPublicPostId = createCommentViaApi(user1Token, otherPublicPostId, Map.of(
                "body", "Bình luận của chính tác giả có từ đm"
        ));

        for (String nonInteractablePostStatus : List.of("HELD_FOR_REVIEW", "HIDDEN")) {
            jdbcTemplate.update(
                    "UPDATE posts SET visibility_status = ? WHERE id = ?",
                    nonInteractablePostStatus, otherPublicPostId
            );
            clearAllCaches();

            mockMvc.perform(get("/api/v1/posts/{postId}/comments", otherPublicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(1)))
                    .andExpect(jsonPath("$.items[0].id").value(ownerCommentOnPublicPostId.toString()))
                    .andExpect(jsonPath("$.items[0].body").value("Bình luận của chính tác giả có từ ***"))
                    .andExpect(jsonPath("$.items[0].canEdit").value(false))
                    .andExpect(jsonPath("$.items[0].rawBody").value(nullValue()));

            // Đồng nhất với PATCH: cố sửa bình luận khi bài gốc không còn công khai -> 403 FORBIDDEN
            mockMvc.perform(patch("/api/v1/comments/{commentId}", ownerCommentOnPublicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Cố sửa khi bài viết đang ẩn\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.error").value("FORBIDDEN"));
        }
    }

    @Test
    void patchProfanityValidationAndAuthorDeleteFlaggedClearsClaim() throws Exception {
        UUID postId = createPostViaApi(user1Token, Map.of("body", "Bài viết kiểm tra PATCH và DELETE bổ sung"));
        UUID commentId = createCommentViaApi(user1Token, postId, Map.of("body", "Bình luận sạch ban đầu"));

        // 1. PATCH bình luận chứa từ thô tục nặng: DB giữ nguyên bản gốc, DTO body che ***, rawBody nguyên bản, canEdit = true
        String profaneUpdatedBody = "Nội dung sửa có từ đm nhưng DB phải giữ nguyên";
        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", profaneUpdatedBody))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value("Nội dung sửa có từ *** nhưng DB phải giữ nguyên"))
                .andExpect(jsonPath("$.rawBody").value(profaneUpdatedBody))
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.contentRevision").value(2));

        String dbBodyAfterPatch = jdbcTemplate.queryForObject(
                "SELECT body FROM comments WHERE id = ?", String.class, commentId);
        assertThat(dbBodyAfterPatch).isEqualTo(profaneUpdatedBody);

        // 2. PATCH với body rỗng / chỉ khoảng trắng / > 2000 ký tự -> 400 VALIDATION_ERROR
        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        mockMvc.perform(patch("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "a".repeat(2001)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 3. Tác giả tự DELETE bình luận PUBLISHED_FLAGGED đang có moderation_claims -> DELETED_BY_AUTHOR, review_status=RESOLVED & xóa sạch claim
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'PUBLISHED_FLAGGED', review_status = 'UNDER_REVIEW' WHERE id = ?",
                commentId
        );
        moderationClaimRepository.save(new ModerationClaimEntity(
                "COMMENT",
                commentId,
                2,
                mod1Id,
                "QUEUED",
                OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)
        ));

        Integer claimsBefore = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'COMMENT' AND entity_id = ?",
                Integer.class, commentId);
        assertThat(claimsBefore).isEqualTo(1);

        mockMvc.perform(delete("/api/v1/comments/{commentId}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        String finalVisibility = jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM comments WHERE id = ?", String.class, commentId);
        String finalReviewStatus = jdbcTemplate.queryForObject(
                "SELECT review_status FROM comments WHERE id = ?", String.class, commentId);
        Integer claimsAfter = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'COMMENT' AND entity_id = ?",
                Integer.class, commentId);

        assertThat(finalVisibility).isEqualTo("DELETED_BY_AUTHOR");
        assertThat(finalReviewStatus).isEqualTo("RESOLVED");
        assertThat(claimsAfter).isZero();
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private UUID createPostViaApi(String bearerToken, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createCommentViaApi(String bearerToken, UUID postId, Map<String, Object> body) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    }

    private String loginAndGetToken(String username, String password) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", username,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private UUID createUser(String username, String email, String rawPassword, Role role) {
        UUID id = UUID.randomUUID();
        transactionTemplate.executeWithoutResult(status -> {
            OffsetDateTime past = OffsetDateTime.now(ZoneOffset.UTC).minusHours(48);
            UserEntity user = userRepository.save(new UserEntity(id, username, email, passwordEncoder.encode(rawPassword), past));
            profileRepository.save(new ProfileEntity(user, username.toUpperCase(), past));
            userRoleRepository.save(new UserRoleEntity(id, role.name(), null, past));
        });
        return id;
    }

    private UUID createMedia(UUID uploaderId, String sha256Seed) {
        UUID id = UUID.randomUUID();
        String checksum = String.format("%064x", Math.abs(sha256Seed.hashCode()));
        mediaFileRepository.save(new MediaFileEntity(
                id,
                uploaderId,
                "uploads/" + id + ".jpg",
                "image/jpeg",
                12_345L,
                checksum,
                OffsetDateTime.now(ZoneOffset.UTC)
        ));
        return id;
    }

    private UUID createConversation(String type, String name, UUID creatorId, List<UUID> participantIds) {
        UUID convId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO conversations (id, type, name, created_by, created_at) VALUES (?, ?, ?, ?, NOW())",
                convId, type, name, creatorId
        );
        for (UUID participantId : participantIds) {
            String roleCode = participantId.equals(creatorId) && "GROUP".equals(type) ? "OWNER" : "MEMBER";
            jdbcTemplate.update(
                    "INSERT INTO conversation_participants (conversation_id, user_id, role_code, joined_at) VALUES (?, ?, ?, NOW())",
                    convId, participantId, roleCode
            );
        }
        return convId;
    }

    private UUID createGroup(String name, GroupPrivacy privacy, GroupStatus status, UUID creatorId) {
        UUID groupId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        GroupEntity group = new GroupEntity(groupId, name, "Mô tả nhóm " + name, null, privacy.name(), creatorId, now);
        group.setStatus(status.name());
        groupRepository.save(group);
        return groupId;
    }

    private void addGroupMember(UUID groupId, UUID userId, GroupRoleCode roleCode, GroupMemberStatus status) {
        groupMemberRepository.save(new GroupMemberEntity(
                groupId, userId, roleCode.name(), status.name(), OffsetDateTime.now(ZoneOffset.UTC)
        ));
    }

    private void insertFriendship(UUID userA, UUID userB, UUID requesterId, String status) {
        UUID low = userA.toString().compareTo(userB.toString()) < 0 ? userA : userB;
        UUID high = userA.toString().compareTo(userB.toString()) < 0 ? userB : userA;
        jdbcTemplate.update(
                "INSERT INTO friendships (user_low_id, user_high_id, requester_id, status, created_at, updated_at) VALUES (?, ?, ?, ?, NOW(), NOW())",
                low, high, requesterId, status
        );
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

    private void clearRateLimitCaches() {
        for (String name : List.of(CacheConfig.CACHE_RATE_LIMIT, CacheConfig.CACHE_DUPLICATE_CONTENT)) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    private void clearAllCaches() {
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
    }
}
