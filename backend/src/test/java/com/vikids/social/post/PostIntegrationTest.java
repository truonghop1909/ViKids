package com.vikids.social.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.common.enums.GroupMemberStatus;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupRoleCode;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.VisibilityStatus;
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
import com.vikids.social.auth.entity.UserRoleEntity;
import com.vikids.social.auth.repository.UserRoleRepository;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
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
class PostIntegrationTest {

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
        // Lùi created_at của tài khoản seed >24h để không chạm hạn mức nick mới (2 bài/10p) trong các test tổng hợp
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
    void publishFirstCreationValidationAndMediaOwnershipConstraints() throws Exception {
        UUID media1 = createMedia(user1Id, "hash-1");
        UUID media2 = createMedia(user1Id, "hash-2");
        UUID otherUserMedia = createMedia(user2Id, "hash-other");
        UUID dmMedia = createMedia(user1Id, "hash-dm");
        attachMediaToDirectMessage(user1Id, user2Id, dmMedia);

        // 1. Tạo bài viết hợp lệ (Publish-First + 2 ảnh) -> 201 Created
        String createPayload = objectMapper.writeValueAsString(Map.of(
                "body", "Chào buổi sáng các bạn ViKids!",
                "mediaIds", List.of(media1, media2)
        ));
        MvcResult createRes = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createPayload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.reviewStatus").value("NOT_REQUIRED"))
                .andExpect(jsonPath("$.riskTier").value("UNKNOWN"))
                .andExpect(jsonPath("$.contentRevision").value(1))
                .andExpect(jsonPath("$.decisionVersion").value(1))
                .andExpect(jsonPath("$.author.username").value("user1"))
                .andExpect(jsonPath("$.media", hasSize(2)))
                .andExpect(jsonPath("$.canEdit").value(true))
                .andExpect(jsonPath("$.canAppeal").value(false))
                .andReturn();

        UUID postId = UUID.fromString(objectMapper.readTree(createRes.getResponse().getContentAsString()).get("id").asText());

        // Xác nhận trong DB: posts = PUBLISHED, moderation_jobs = QUEUED, audit_logs có bản ghi POST_CREATED, media đã gắn post_id
        String dbVisibility = jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM posts WHERE id = ?", String.class, postId);
        assertThat(dbVisibility).isEqualTo("PUBLISHED");

        Integer jobCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_jobs WHERE entity_type = 'POST' AND entity_id = ? AND status = 'QUEUED' AND content_revision = 1",
                Integer.class, postId);
        assertThat(jobCount).isEqualTo(1);

        Integer auditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'POST_CREATED' AND after_visibility = 'PUBLISHED'",
                Integer.class, postId);
        assertThat(auditCount).isEqualTo(1);

        Integer attachedMediaCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM media_files WHERE post_id = ?", Integer.class, postId);
        assertThat(attachedMediaCount).isEqualTo(2);

        clearRateLimitCaches();

        // 2. Từ chối body > 5000 ký tự -> 400
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "a".repeat(5001)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 3. Từ chối mediaIds > 4 ảnh -> 400
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "mediaIds", List.of(
                                        UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(),
                                        UUID.randomUUID(), UUID.randomUUID()
                                )
                        ))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        // 4. Từ chối rỗng cả 3 trường -> 400
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"   \",\"mediaIds\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        clearRateLimitCaches();

        // 5. Từ chối mediaId của người khác -> 403
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("mediaIds", List.of(otherUserMedia)))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // 6. Từ chối mediaId đã gắn vào bài viết trước đó -> 409
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("mediaIds", List.of(media1)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));

        // 7. Từ chối mediaId đã gắn vào direct_messages -> 409
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("mediaIds", List.of(dmMedia)))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));
    }

    @Test
    void idempotencyKeyReplayConflictInvalidFormatAndSyncWithRateLimitFilter() throws Exception {
        // 1. Key sai định dạng -> 400 VALIDATION_ERROR
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(PostController.HEADER_IDEMPOTENCY_KEY, "invalid-not-uuid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Test key sai\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        clearRateLimitCaches();

        // 2. Tạo bài lần đầu với Idempotency-Key hợp lệ -> 201 Created
        String idempotencyKey = UUID.randomUUID().toString();
        String payloadOrderA = "{\"body\":\"Bài viết idempotent đồng bộ RateLimitFilter\",\"groupId\":null}";
        String payloadOrderB = "{\"groupId\":null,\"body\":\"Bài viết idempotent đồng bộ RateLimitFilter\"}";

        MvcResult firstRes = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(PostController.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payloadOrderA))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(PostController.HEADER_IDEMPOTENCY_REPLAYED))
                .andReturn();

        String createdId = objectMapper.readTree(firstRes.getResponse().getContentAsString()).get("id").asText();

        // 3. Gửi lại 3 lần với cùng key + cùng nội dung (kể cả khác thứ tự key JSON) -> 200 OK + Idempotency-Replayed: true
        // Đồng thời xác minh RateLimitFilter nhận diện đúng replay qua canonicalJsonSha256 nên KHÔNG chặn oan Lớp 2 (duplicateMaxRepeats=3)
        for (int i = 0; i < 3; i++) {
            mockMvc.perform(post("/api/v1/posts")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .header(PostController.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(i % 2 == 0 ? payloadOrderB : payloadOrderA))
                    .andExpect(status().isOk())
                    .andExpect(header().string(PostController.HEADER_IDEMPOTENCY_REPLAYED, "true"))
                    .andExpect(jsonPath("$.id").value(createdId));
        }

        Integer postCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM posts WHERE author_id = ?", Integer.class, user1Id);
        assertThat(postCount).isEqualTo(1);

        clearRateLimitCaches();

        // 4. Trùng key nhưng khác payload -> 409 IDEMPOTENCY_CONFLICT
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .header(PostController.HEADER_IDEMPOTENCY_KEY, idempotencyKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Nội dung hoàn toàn khác\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void patchDeleteAndGroupOwnerDeleteViaGroupRolePermissions() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");

        // 1. Tạo bài cá nhân và sửa khi PUBLISHED -> tăng content_revision, giữ PUBLISHED, tạo job mới
        UUID personalPostId = createPostViaApi(user1Token, Map.of("body", "Nội dung bản 1"));
        // Nạp vào cache postDetails để kiểm tra evict sau PATCH
        mockMvc.perform(get("/api/v1/posts/{postId}", personalPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value("Nội dung bản 1"));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(personalPostId)).isNotNull();

        mockMvc.perform(patch("/api/v1/posts/{postId}", personalPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Nội dung bản 2\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contentRevision").value(2))
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andExpect(jsonPath("$.body").value("Nội dung bản 2"));

        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(personalPostId)).isNull();
        Integer rev2Jobs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_jobs WHERE entity_type = 'POST' AND entity_id = ? AND content_revision = 2 AND status = 'QUEUED'",
                Integer.class, personalPostId);
        assertThat(rev2Jobs).isEqualTo(1);

        // 2. Sửa khi PUBLISHED_FLAGGED -> giữ nguyên PUBLISHED_FLAGGED và tăng revision = 3
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'PUBLISHED_FLAGGED' WHERE id = ?", personalPostId);
        mockMvc.perform(patch("/api/v1/posts/{postId}", personalPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Nội dung bản 3\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contentRevision").value(3))
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED_FLAGGED"));

        // 3. Người khác sửa -> 403 FORBIDDEN
        mockMvc.perform(patch("/api/v1/posts/{postId}", personalPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Cố tình sửa bài người khác\"}"))
                .andExpect(status().isForbidden());

        // 4. Cấm sửa (409) & cấm tác giả tự xóa (403) khi HELD_FOR_REVIEW hoặc HIDDEN
        for (String lockedStatus : List.of("HELD_FOR_REVIEW", "HIDDEN")) {
            jdbcTemplate.update("UPDATE posts SET visibility_status = ? WHERE id = ?", lockedStatus, personalPostId);

            mockMvc.perform(patch("/api/v1/posts/{postId}", personalPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Cố sửa khi đang khóa\"}"))
                    .andExpect(status().isConflict());

            mockMvc.perform(delete("/api/v1/posts/{postId}", personalPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                    .andExpect(status().isForbidden());
        }

        // 5. Trả lại PUBLISHED để tác giả xóa mềm -> DELETED_BY_AUTHOR, và sau đó cấm sửa
        clearRateLimitCaches();
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'PUBLISHED' WHERE id = ?", personalPostId);
        mockMvc.perform(delete("/api/v1/posts/{postId}", personalPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM posts WHERE id = ?", String.class, personalPostId))
                .isEqualTo("DELETED_BY_AUTHOR");

        mockMvc.perform(patch("/api/v1/posts/{postId}", personalPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Sửa sau khi xóa\"}"))
                .andExpect(status().isConflict());

        // 6. Chủ nhóm (OWNER qua GROUP_POST:DELETE_ANY) xóa bài vi phạm trong nhóm -> HIDDEN + xóa moderation_claims + audit_logs
        UUID groupId = createGroup("CLB Khoa Học", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(groupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(groupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);
        addGroupMember(groupId, user3Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        clearRateLimitCaches();
        UUID groupPostId = createPostViaApi(user2Token, Map.of(
                "body", "Bài viết trong CLB Khoa Học",
                "groupId", groupId.toString()
        ));

        // Gắn 1 moderation_claim đang mở cho bài trong nhóm
        moderationClaimRepository.save(new ModerationClaimEntity(
                "POST", groupPostId, 1, mod1Id, "QUEUED", OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)
        ));
        // Nạp bài vào cache postDetails
        mockMvc.perform(get("/api/v1/posts/{postId}", groupPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.group.id").value(groupId.toString()))
                .andExpect(jsonPath("$.group.name").value("CLB Khoa Học"));

        // MEMBER khác (user3) xóa bài của user2 -> 403 FORBIDDEN
        mockMvc.perform(delete("/api/v1/posts/{postId}", groupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isForbidden());

        // OWNER (user1) xóa bài của user2 -> 204 No Content, HIDDEN, nhả claim, ghi audit_logs, evict cache
        mockMvc.perform(delete("/api/v1/posts/{postId}", groupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM posts WHERE id = ?", String.class, groupPostId))
                .isEqualTo("HIDDEN");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'POST' AND entity_id = ?",
                Integer.class, groupPostId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'GROUP_OWNER_POST_HIDDEN' AND after_visibility = 'HIDDEN'",
                Integer.class, groupPostId)).isEqualTo(1);
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(groupPostId)).isNull();
    }

    @Test
    void shareLikePrivateGroupShareBanAndRedactedSharedPost() throws Exception {
        UUID publicOrigId = createPostViaApi(user1Token, Map.of("body", "Bài gốc công khai rất hay"));

        // 1. Chia sẻ bài công khai -> 201 Created, sharedPost.available = true
        UUID sharePostId = createPostViaApi(user2Token, Map.of(
                "body", "Mình chia sẻ lại cho mọi người đọc",
                "sharedPostId", publicOrigId.toString()
        ));

        mockMvc.perform(get("/api/v1/posts/{postId}", sharePostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sharedPost.id").value(publicOrigId.toString()))
                .andExpect(jsonPath("$.sharedPost.available").value(true))
                .andExpect(jsonPath("$.sharedPost.body").value("Bài gốc công khai rất hay"));

        // 2. CẤM chia sẻ bài từ nhóm PRIVATE ra ngoài (kể cả với thành viên APPROVED/OWNER) -> 403 FORBIDDEN
        UUID privateGroupId = createGroup("Nhóm Kín Lớp 5A", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(privateGroupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        UUID privatePostId = createPostViaApi(user1Token, Map.of(
                "body", "Thông báo nội bộ nhóm kín",
                "groupId", privateGroupId.toString()
        ));

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Cố tình share bài nhóm kín ra ngoài",
                                "sharedPostId", privatePostId.toString()
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // 3. Khi bài gốc chuyển HELD_FOR_REVIEW hoặc HIDDEN -> bài share tự ẩn/lược nội dung bài gốc
        for (String hiddenStatus : List.of("HELD_FOR_REVIEW", "HIDDEN")) {
            jdbcTemplate.update("UPDATE posts SET visibility_status = ? WHERE id = ?", hiddenStatus, publicOrigId);
            cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).evict(publicOrigId);

            mockMvc.perform(get("/api/v1/posts/{postId}", sharePostId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.sharedPost.id").value(publicOrigId.toString()))
                    .andExpect(jsonPath("$.sharedPost.available").value(false))
                    .andExpect(jsonPath("$.sharedPost.body").value(nullValue()))
                    .andExpect(jsonPath("$.sharedPost.media", hasSize(0)));
        }

        // 4. Like & Unlike idempotent + cập nhật likeCount / likedByMe + evict cache
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'PUBLISHED' WHERE id = ?", publicOrigId);
        cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).evict(publicOrigId);

        mockMvc.perform(post("/api/v1/posts/{postId}/like", publicOrigId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.likedByMe").value(true));

        // Bấm like lần 2 -> vẫn 200 OK và likeCount không bị tăng thành 2
        mockMvc.perform(post("/api/v1/posts/{postId}/like", publicOrigId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.likedByMe").value(true));

        mockMvc.perform(get("/api/v1/posts/{postId}", publicOrigId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(1))
                .andExpect(jsonPath("$.likedByMe").value(true));

        // Bỏ like 2 lần (idempotent) -> likeCount = 0
        mockMvc.perform(delete("/api/v1/posts/{postId}/like", publicOrigId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(0))
                .andExpect(jsonPath("$.likedByMe").value(false));

        mockMvc.perform(delete("/api/v1/posts/{postId}/like", publicOrigId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.likeCount").value(0))
                .andExpect(jsonPath("$.likedByMe").value(false));
    }

    @Test
    void feedPostDetailAuthorPostsRbacBlockGroupsAndStrictRoleSeparation() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        UUID user4Id = createUser("user4", "user4@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");
        String user4Token = loginAndGetToken("user4", "User1234!");

        // Quan hệ: user1 <-> user2 bạn bè ACCEPTED; user1 chặn user3 BLOCKED
        insertFriendship(user1Id, user2Id, user1Id, "ACCEPTED");
        insertFriendship(user1Id, user3Id, user1Id, "BLOCKED");

        // Nhóm: PUBLIC ACTIVE, PRIVATE ACTIVE (user1 OWNER, user2 APPROVED, user4 PENDING), và nhóm SUSPENDED
        UUID publicGroupId = createGroup("CLB Đọc Sách", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(publicGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);

        UUID privateGroupId = createGroup("CLB Vẽ Kín", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(privateGroupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);
        addGroupMember(privateGroupId, user4Id, GroupRoleCode.MEMBER, GroupMemberStatus.PENDING);

        UUID suspendedGroupId = createGroup("Nhóm Vi Phạm", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(suspendedGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);

        // Tạo các bài viết
        UUID publicPostId = createPostViaApi(user1Token, Map.of("body", "Bài công khai Doraemon kỳ diệu"));
        UUID publicGroupPostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài trong nhóm PUBLIC",
                "groupId", publicGroupId.toString()
        ));
        UUID privateGroupPostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài bí mật trong nhóm PRIVATE",
                "groupId", privateGroupId.toString()
        ));
        UUID suspendedGroupPostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài trong nhóm sắp bị đình chỉ",
                "groupId", suspendedGroupId.toString()
        ));
        clearRateLimitCaches();
        UUID heldPostId = createPostViaApi(user1Token, Map.of("body", "Bài đang HELD_FOR_REVIEW"));
        UUID hiddenPostId = createPostViaApi(user1Token, Map.of("body", "Bài đang HIDDEN"));
        UUID user3PostId = createPostViaApi(user3Token, Map.of("body", "Bài của user3 bị chặn 2 chiều"));
        UUID user4PostId = createPostViaApi(user4Token, Map.of("body", "Bài của người lạ user4"));

        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", suspendedGroupId);
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW' WHERE id = ?", heldPostId);
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenPostId);
        clearAllCaches();

        // 1. Guest: thấy bài công khai & nhóm PUBLIC; KHÔNG thấy nhóm PRIVATE, SUSPENDED, HELD_FOR_REVIEW, HIDDEN
        mockMvc.perform(get("/api/v1/feed"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem(publicPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", hasItem(publicGroupPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", hasItem(user3PostId.toString())))
                .andExpect(jsonPath("$.items[*].id", hasItem(user4PostId.toString())))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(privateGroupPostId.toString()))))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(suspendedGroupPostId.toString()))))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(heldPostId.toString()))))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(hiddenPostId.toString()))));

        mockMvc.perform(get("/api/v1/feed").param("tab", "friends"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));

        mockMvc.perform(get("/api/v1/posts/{postId}", privateGroupPostId))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/posts/{postId}", heldPostId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/posts/{postId}", hiddenPostId))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/posts/{postId}", suspendedGroupPostId))
                .andExpect(status().isNotFound());

        // 2. user2 (APPROVED trong nhóm PRIVATE, bạn bè của user1): thấy bài PRIVATE, KHÔNG cache bài PRIVATE vào postDetails
        mockMvc.perform(get("/api/v1/posts/{postId}", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk());
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(publicPostId)).isNotNull();

        mockMvc.perform(get("/api/v1/posts/{postId}", privateGroupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.group.privacy").value("PRIVATE"));
        // Tuyệt đối không lưu bài nhóm PRIVATE vào cache postDetails (RULE-P01)
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(privateGroupPostId)).isNull();

        // user4 (PENDING, chưa APPROVED) -> 403 FORBIDDEN khi xem bài nhóm PRIVATE
        mockMvc.perform(get("/api/v1/posts/{postId}", privateGroupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user4Token))
                .andExpect(status().isForbidden());

        // Feed tab=friends & ?q= của user2
        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .param("tab", "friends"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem(publicPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", hasItem(privateGroupPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(user4PostId.toString()))));

        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .param("q", "Doraemon"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(publicPostId.toString()));

        // 3. Chặn 2 chiều BLOCKED (user1 <-> user3) ẩn bài trên cả /feed, /posts/{id}, /users/{username}/posts
        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", not(hasItem(user3PostId.toString()))));
        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", not(hasItem(publicPostId.toString()))));

        mockMvc.perform(get("/api/v1/posts/{postId}", user3PostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/posts/{postId}", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isNotFound());

        mockMvc.perform(get("/api/v1/users/user3/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/users/user1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isNotFound());

        // 4. GET /users/{username}/posts: user1 thấy thêm HELD_FOR_REVIEW/HIDDEN của mình; user2 không thấy HELD_FOR_REVIEW/HIDDEN
        mockMvc.perform(get("/api/v1/users/user1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem(heldPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", hasItem(hiddenPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(suspendedGroupPostId.toString()))));

        mockMvc.perform(get("/api/v1/users/user1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].id", hasItem(privateGroupPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(heldPostId.toString()))))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(hiddenPostId.toString()))));

        // 5. Strict Role Separation: MODERATOR & ADMIN gọi mọi API bài viết/Feed đều nhận 403 FORBIDDEN (RULE-S01)
        for (String staffToken : List.of(mod1Token, adminToken)) {
            mockMvc.perform(get("/api/v1/feed").header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/users/user1/posts").header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/posts/{postId}", publicPostId).header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId).header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/posts")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Staff thử đăng bài\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(patch("/api/v1/posts/{postId}", publicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"body\":\"Staff thử sửa bài\"}"))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/v1/posts/{postId}", publicPostId).header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/posts/{postId}/like", publicPostId).header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete("/api/v1/posts/{postId}/like", publicPostId).header(HttpHeaders.AUTHORIZATION, "Bearer " + staffToken))
                    .andExpect(status().isForbidden());
        }
    }

    @Test
    void postViewAtomicIncrementDedupWithinCacheWindowAndRbac() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");
        insertFriendship(user1Id, user3Id, user1Id, "BLOCKED");

        UUID publicPostId = createPostViaApi(user1Token, Map.of("body", "Bài viết kiểm thử lượt xem"));
        UUID privateGroupId = createGroup("Nhóm Kín View", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        UUID privatePostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài nhóm kín kiểm thử view",
                "groupId", privateGroupId.toString()
        ));
        UUID hiddenPostId = createPostViaApi(user1Token, Map.of("body", "Bài ẩn kiểm thử view"));
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenPostId);
        clearAllCaches();

        // 1. user1 xem lần đầu -> tăng lên 1; spam F5 2 lần tiếp trong cửa sổ cache -> giữ nguyên 1
        mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.postId").value(publicPostId.toString()))
                .andExpect(jsonPath("$.viewCount").value(1));

        mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(1));

        // 2. user2 xem -> tăng lên 2
        mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(2));

        // 3. Guest IP1 xem 2 lần -> chỉ tăng 1 (lên 3); Guest IP2 xem -> tăng lên 4
        mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.11");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(3));

        mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.11");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(3));

        mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId)
                        .with(req -> {
                            req.setRemoteAddr("10.0.0.22");
                            return req;
                        }))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(4));

        // 4. RBAC trên /view: nhóm PRIVATE (user2 không phải member -> 403), HIDDEN (user2 -> 404), BLOCKED (user3 -> 404)
        mockMvc.perform(post("/api/v1/posts/{postId}/view", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/posts/{postId}/view", hiddenPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(post("/api/v1/posts/{postId}/view", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isNotFound());

        // Tác giả xem bài HIDDEN của chính mình không được tăng view_count
        mockMvc.perform(post("/api/v1/posts/{postId}/view", hiddenPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(0));
    }

    @Test
    void profanityMaskerKeepsRawBodyInDbAndOnlyExposesRawBodyWhenCanEdit() throws Exception {
        String originalText = "Đm trời nóng phát điên, con chó nhà mình ngoan lắm, không vcl đâu, chết cười vì bài toán ngu.";
        String expectedMasked = "*** trời nóng phát điên, con chó nhà mình ngoan lắm, không *** đâu, chết cười vì bài toán ngu.";

        UUID postId = createPostViaApi(user1Token, Map.of("body", originalText));

        // 1. PostgreSQL luôn lưu nguyên văn bản gốc (tuyệt đối không ghi ***)
        String dbBody = jdbcTemplate.queryForObject("SELECT body FROM posts WHERE id = ?", String.class, postId);
        assertThat(dbBody).isEqualTo(originalText);

        // 2. Tác giả (canEdit == true): body bị che ***, rawBody trả nguyên văn gốc; từ đa nghĩa (điên, chó, chết, ngu) giữ nguyên
        mockMvc.perform(get("/api/v1/posts/{postId}", postId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value(expectedMasked))
                .andExpect(jsonPath("$.rawBody").value(originalText))
                .andExpect(jsonPath("$.canEdit").value(true));

        // 3. Người dùng khác & Guest (canEdit == false): body bị che ***, rawBody = null
        mockMvc.perform(get("/api/v1/posts/{postId}", postId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value(expectedMasked))
                .andExpect(jsonPath("$.rawBody").value(nullValue()))
                .andExpect(jsonPath("$.canEdit").value(false));

        mockMvc.perform(get("/api/v1/posts/{postId}", postId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value(expectedMasked))
                .andExpect(jsonPath("$.rawBody").value(nullValue()))
                .andExpect(jsonPath("$.canEdit").value(false));

        // 4. Khi bài chuyển HELD_FOR_REVIEW (canEdit == false kể cả với tác giả): rawBody = null, canAppeal = true
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW' WHERE id = ?", postId);
        cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).evict(postId);

        mockMvc.perform(get("/api/v1/posts/{postId}", postId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value(expectedMasked))
                .andExpect(jsonPath("$.rawBody").value(nullValue()))
                .andExpect(jsonPath("$.canEdit").value(false))
                .andExpect(jsonPath("$.canAppeal").value(true));
    }

    @Test
    void deletePostIncrementsDecisionVersionResolvesOpenReviewBlocksInactiveGroupsAndAlreadyHiddenConflict() throws Exception {
        // 1. Tác giả xóa mềm bài đang UNDER_REVIEW (PUBLISHED_FLAGGED): tăng decision_version, chuyển review_status = RESOLVED, xóa moderation_claims
        UUID authorReviewPostId = createPostViaApi(user1Token, Map.of("body", "Bài viết đang trong hàng chờ review"));
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'PUBLISHED_FLAGGED', review_status = 'UNDER_REVIEW' WHERE id = ?",
                authorReviewPostId
        );
        moderationClaimRepository.save(new ModerationClaimEntity(
                "POST", authorReviewPostId, 1, mod1Id, "UNDER_REVIEW", OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)
        ));

        mockMvc.perform(delete("/api/v1/posts/{postId}", authorReviewPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM posts WHERE id = ?", String.class, authorReviewPostId))
                .isEqualTo("DELETED_BY_AUTHOR");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT review_status FROM posts WHERE id = ?", String.class, authorReviewPostId))
                .isEqualTo("RESOLVED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT decision_version FROM posts WHERE id = ?", Integer.class, authorReviewPostId))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'POST' AND entity_id = ?",
                Integer.class, authorReviewPostId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT decision_version FROM audit_logs WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'POST_DELETED_BY_AUTHOR'",
                Integer.class, authorReviewPostId)).isEqualTo(2);

        // 1b. Tác giả xóa mềm bài đang QUEUED (PUBLISHED): tăng decision_version, chuyển review_status = RESOLVED, xóa moderation_claims
        clearRateLimitCaches();
        UUID authorQueuedPostId = createPostViaApi(user1Token, Map.of("body", "Bài viết đang QUEUED chờ kiểm duyệt"));
        jdbcTemplate.update("UPDATE posts SET review_status = 'QUEUED' WHERE id = ?", authorQueuedPostId);
        moderationClaimRepository.save(new ModerationClaimEntity(
                "POST", authorQueuedPostId, 1, mod1Id, "QUEUED", OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)
        ));

        mockMvc.perform(delete("/api/v1/posts/{postId}", authorQueuedPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT review_status FROM posts WHERE id = ?", String.class, authorQueuedPostId))
                .isEqualTo("RESOLVED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT decision_version FROM posts WHERE id = ?", Integer.class, authorQueuedPostId))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'POST' AND entity_id = ?",
                Integer.class, authorQueuedPostId)).isZero();

        // 2. Tác giả không thể xóa bài trong nhóm ARCHIVED hoặc SUSPENDED -> 403 FORBIDDEN
        UUID archivedGroupId = createGroup("Nhóm Lưu Trữ", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(archivedGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        clearRateLimitCaches();
        UUID archivedGroupPostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài trong nhóm sắp lưu trữ",
                "groupId", archivedGroupId.toString()
        ));
        jdbcTemplate.update("UPDATE groups SET status = 'ARCHIVED' WHERE id = ?", archivedGroupId);

        mockMvc.perform(delete("/api/v1/posts/{postId}", archivedGroupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden());

        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", archivedGroupId);
        mockMvc.perform(delete("/api/v1/posts/{postId}", archivedGroupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden());

        // 3. Chủ nhóm ẩn bài đang UNDER_REVIEW -> tăng decision_version, chuyển review_status = RESOLVED, xóa claim;
        //    sau đó gọi ẩn lại bài đã HIDDEN (đang APPEALED + có claim mới) -> 409 CONFLICT, giữ nguyên claim & không ghi audit giả
        UUID activeGroupId = createGroup("CLB Toán Học", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(activeGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(activeGroupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);
        clearRateLimitCaches();
        UUID groupPostId = createPostViaApi(user2Token, Map.of(
                "body", "Bài thành viên vi phạm nội quy",
                "groupId", activeGroupId.toString()
        ));
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW', review_status = 'UNDER_REVIEW' WHERE id = ?",
                groupPostId
        );
        moderationClaimRepository.save(new ModerationClaimEntity(
                "POST", groupPostId, 1, mod1Id, "UNDER_REVIEW", OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)
        ));

        mockMvc.perform(delete("/api/v1/posts/{postId}", groupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());

        assertThat(jdbcTemplate.queryForObject(
                "SELECT visibility_status FROM posts WHERE id = ?", String.class, groupPostId))
                .isEqualTo("HIDDEN");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT review_status FROM posts WHERE id = ?", String.class, groupPostId))
                .isEqualTo("RESOLVED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT decision_version FROM posts WHERE id = ?", Integer.class, groupPostId))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'POST' AND entity_id = ?",
                Integer.class, groupPostId)).isZero();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT decision_version FROM audit_logs WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'GROUP_OWNER_POST_HIDDEN'",
                Integer.class, groupPostId)).isEqualTo(2);

        // Mô phỏng bài đã HIDDEN đang được kháng nghị (APPEALED) và có claim mới của Moderator
        jdbcTemplate.update("UPDATE posts SET review_status = 'APPEALED' WHERE id = ?", groupPostId);
        moderationClaimRepository.save(new ModerationClaimEntity(
                "POST", groupPostId, 2, mod1Id, "APPEALED", OffsetDateTime.now(ZoneOffset.UTC).plusMinutes(10)
        ));

        mockMvc.perform(delete("/api/v1/posts/{postId}", groupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("CONFLICT"));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT review_status FROM posts WHERE id = ?", String.class, groupPostId))
                .isEqualTo("APPEALED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT decision_version FROM posts WHERE id = ?", Integer.class, groupPostId))
                .isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = 'POST' AND entity_id = ?",
                Integer.class, groupPostId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'GROUP_OWNER_POST_HIDDEN'",
                Integer.class, groupPostId)).isEqualTo(1);
    }

    @Test
    void formerPrivateGroupMemberCannotEditGroupPostOrSeePrivateGroupPostOnSelfProfile() throws Exception {
        UUID privateGroupId = createGroup("Nhóm Kín Cựu Thành Viên", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(privateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(privateGroupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        UUID publicPostId = createPostViaApi(user2Token, Map.of("body", "Bài cá nhân công khai của user2"));
        UUID privateGroupPostId = createPostViaApi(user2Token, Map.of(
                "body", "Bài user2 đăng khi còn là thành viên nhóm kín",
                "groupId", privateGroupId.toString()
        ));

        // Khi còn là thành viên APPROVED: user2 thấy cả 2 bài trên profile cá nhân và sửa được bài trong nhóm
        mockMvc.perform(get("/api/v1/users/user2/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(2))
                .andExpect(jsonPath("$.items[*].id", hasItem(publicPostId.toString())))
                .andExpect(jsonPath("$.items[*].id", hasItem(privateGroupPostId.toString())));

        mockMvc.perform(patch("/api/v1/posts/{postId}", privateGroupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Nội dung sửa khi còn trong nhóm\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contentRevision").value(2));

        // Sau khi user2 rời/bị gỡ khỏi nhóm PRIVATE
        jdbcTemplate.update(
                "DELETE FROM group_members WHERE group_id = ? AND user_id = ?",
                privateGroupId, user2Id
        );
        clearAllCaches();

        // 1. Cựu thành viên KHÔNG được sửa bài trong nhóm -> 403 FORBIDDEN
        mockMvc.perform(patch("/api/v1/posts/{postId}", privateGroupPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Cố tình sửa sau khi rời nhóm\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));

        // 2. Profile cá nhân của cựu thành viên (findSelfProfilePosts + countQuery) KHÔNG trả bài nhóm PRIVATE
        mockMvc.perform(get("/api/v1/users/user2/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalItems").value(1))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].id").value(publicPostId.toString()))
                .andExpect(jsonPath("$.items[*].id", not(hasItem(privateGroupPostId.toString()))));
    }

    @Test
    void sharePostEvictsOriginalPostDetailsCacheOnCreateAuthorDeleteAndGroupOwnerHide() throws Exception {
        UUID origPostId = createPostViaApi(user1Token, Map.of("body", "Bài gốc kiểm thử cache shareCount"));

        // 1. Nạp bài gốc vào cache postDetails với shareCount = 0
        mockMvc.perform(get("/api/v1/posts/{postId}", origPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareCount").value(0));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(origPostId)).isNotNull();

        // 2. Tạo bài chia sẻ -> evict cache bài gốc, shareCount cập nhật lên 1
        UUID sharePostId = createPostViaApi(user2Token, Map.of(
                "body", "Chia sẻ bài viết hay",
                "sharedPostId", origPostId.toString()
        ));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(origPostId)).isNull();
        mockMvc.perform(get("/api/v1/posts/{postId}", origPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareCount").value(1));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(origPostId)).isNotNull();

        // 3. Tác giả xóa bài chia sẻ -> evict cache bài gốc, shareCount về 0
        mockMvc.perform(delete("/api/v1/posts/{postId}", sharePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNoContent());
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(origPostId)).isNull();
        mockMvc.perform(get("/api/v1/posts/{postId}", origPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareCount").value(0));

        // 4. Tạo bài chia sẻ trong nhóm, rồi chủ nhóm ẩn -> evict cache bài gốc, shareCount về 0
        UUID groupId = createGroup("CLB Chia Sẻ", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(groupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(groupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);
        clearRateLimitCaches();
        UUID groupSharePostId = createPostViaApi(user2Token, Map.of(
                "body", "Chia sẻ bài vào nhóm",
                "sharedPostId", origPostId.toString(),
                "groupId", groupId.toString()
        ));
        mockMvc.perform(get("/api/v1/posts/{postId}", origPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareCount").value(1));
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(origPostId)).isNotNull();

        mockMvc.perform(delete("/api/v1/posts/{postId}", groupSharePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isNoContent());
        assertThat(cacheManager.getCache(CacheConfig.CACHE_POST_DETAILS).get(origPostId)).isNull();
        mockMvc.perform(get("/api/v1/posts/{postId}", origPostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shareCount").value(0));
    }

    @Test
    void validateSharedPostPreventsExistenceOracleWithConsistent404And403() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        UUID suspendedUserId = createUser("user4", "user4@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");
        String suspendedUserToken = loginAndGetToken("user4", "User1234!");
        insertFriendship(user1Id, user3Id, user1Id, "BLOCKED");

        UUID heldPostId = createPostViaApi(user1Token, Map.of("body", "Bài HELD_FOR_REVIEW"));
        UUID hiddenPostId = createPostViaApi(user1Token, Map.of("body", "Bài HIDDEN"));
        UUID blockedAuthorPostId = createPostViaApi(user1Token, Map.of("body", "Bài của tác giả bị chặn 2 chiều"));
        UUID suspendedAuthorPostId = createPostViaApi(suspendedUserToken, Map.of("body", "Bài của tác giả sắp bị khóa"));

        UUID suspendedPrivateGroupId = createGroup("Nhóm Kín Bị Đình Chỉ", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(suspendedPrivateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(suspendedPrivateGroupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);
        clearRateLimitCaches();
        UUID suspendedGroupPostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài trong nhóm kín sắp đình chỉ",
                "groupId", suspendedPrivateGroupId.toString()
        ));

        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW' WHERE id = ?", heldPostId);
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenPostId);
        jdbcTemplate.update("UPDATE users SET status = 'SUSPENDED' WHERE id = ?", suspendedUserId);
        jdbcTemplate.update("UPDATE groups SET status = 'SUSPENDED' WHERE id = ?", suspendedPrivateGroupId);
        clearAllCaches();

        // 1. Người khác chia sẻ bài HELD_FOR_REVIEW / HIDDEN -> 404 (không rò rỉ sự tồn tại)
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử share bài HELD của người khác",
                                "sharedPostId", heldPostId.toString()
                        ))))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử share bài HIDDEN của người khác",
                                "sharedPostId", hiddenPostId.toString()
                        ))))
                .andExpect(status().isNotFound());

        // 2. Chính tác giả tự chia sẻ bài HELD_FOR_REVIEW / HIDDEN của mình -> giữ 403 FORBIDDEN
        clearRateLimitCaches();
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Tác giả tự share bài HELD",
                                "sharedPostId", heldPostId.toString()
                        ))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Tác giả tự share bài HIDDEN",
                                "sharedPostId", hiddenPostId.toString()
                        ))))
                .andExpect(status().isForbidden());

        // 3. BLOCKED 2 chiều, tác giả SUSPENDED, nhóm SUSPENDED/ARCHIVED -> 404
        clearRateLimitCaches();
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Người bị chặn thử share",
                                "sharedPostId", blockedAuthorPostId.toString()
                        ))))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử share bài tác giả SUSPENDED",
                                "sharedPostId", suspendedAuthorPostId.toString()
                        ))))
                .andExpect(status().isNotFound());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử share bài nhóm SUSPENDED",
                                "sharedPostId", suspendedGroupPostId.toString()
                        ))))
                .andExpect(status().isNotFound());

        jdbcTemplate.update("UPDATE groups SET status = 'ARCHIVED' WHERE id = ?", suspendedPrivateGroupId);
        clearRateLimitCaches();
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử share bài nhóm ARCHIVED",
                                "sharedPostId", suspendedGroupPostId.toString()
                        ))))
                .andExpect(status().isNotFound());

        // 4. Nhóm PRIVATE đang ACTIVE vẫn trả 403 FORBIDDEN (quy tắc cấm chia sẻ bài nhóm kín ra ngoài)
        jdbcTemplate.update("UPDATE groups SET status = 'ACTIVE' WHERE id = ?", suspendedPrivateGroupId);
        clearRateLimitCaches();
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thử share bài nhóm PRIVATE ACTIVE",
                                "sharedPostId", suspendedGroupPostId.toString()
                        ))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("FORBIDDEN"));
    }

    @Test
    void createPostGroupGuardLikeRbacAndPatchBlankBodyEdgeCases() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");
        insertFriendship(user1Id, user3Id, user1Id, "BLOCKED");

        UUID activePrivateGroupId = createGroup("Nhóm Kín Test Biên", GroupPrivacy.PRIVATE, GroupStatus.ACTIVE, user1Id);
        addGroupMember(activePrivateGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(activePrivateGroupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.PENDING);

        UUID suspendedGroupId = createGroup("Nhóm Bị Đình Chỉ", GroupPrivacy.PUBLIC, GroupStatus.SUSPENDED, user1Id);
        addGroupMember(suspendedGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);

        UUID archivedGroupId = createGroup("Nhóm Đã Lưu Trữ", GroupPrivacy.PUBLIC, GroupStatus.ARCHIVED, user1Id);
        addGroupMember(archivedGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);

        // 1. POST /posts với groupId SUSPENDED / ARCHIVED / thành viên PENDING / người ngoài -> 403 FORBIDDEN
        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Đăng vào nhóm SUSPENDED",
                                "groupId", suspendedGroupId.toString()
                        ))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Đăng vào nhóm ARCHIVED",
                                "groupId", archivedGroupId.toString()
                        ))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Thành viên PENDING đăng vào nhóm",
                                "groupId", activePrivateGroupId.toString()
                        ))))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Người ngoài đăng vào nhóm",
                                "groupId", activePrivateGroupId.toString()
                        ))))
                .andExpect(status().isForbidden());

        // 2. POST /posts/{id}/like RBAC: ngoài nhóm PRIVATE (403), BLOCKED (404), HELD_FOR_REVIEW/HIDDEN (tác giả 403, người khác 404)
        clearRateLimitCaches();
        UUID privatePostId = createPostViaApi(user1Token, Map.of(
                "body", "Bài nhóm kín kiểm thử like RBAC",
                "groupId", activePrivateGroupId.toString()
        ));
        UUID publicPostId = createPostViaApi(user1Token, Map.of("body", "Bài công khai kiểm thử like RBAC"));
        UUID heldPostId = createPostViaApi(user1Token, Map.of("body", "Bài HELD kiểm thử like RBAC"));
        UUID hiddenPostId = createPostViaApi(user1Token, Map.of("body", "Bài HIDDEN kiểm thử like RBAC"));
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HELD_FOR_REVIEW' WHERE id = ?", heldPostId);
        jdbcTemplate.update("UPDATE posts SET visibility_status = 'HIDDEN' WHERE id = ?", hiddenPostId);

        mockMvc.perform(post("/api/v1/posts/{postId}/like", privatePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/posts/{postId}/like", publicPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isNotFound());

        for (UUID nonPublicPostId : List.of(heldPostId, hiddenPostId)) {
            mockMvc.perform(post("/api/v1/posts/{postId}/like", nonPublicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/v1/posts/{postId}/like", nonPublicPostId)
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                    .andExpect(status().isNotFound());
        }

        // 3. PATCH /posts/{id} xóa trắng body: bài thuần chữ -> 400 VALIDATION_ERROR; bài có ảnh hoặc sharedPostId -> 200 OK
        clearRateLimitCaches();
        UUID textOnlyPostId = createPostViaApi(user2Token, Map.of("body", "Bài thuần chữ"));
        UUID mediaId = createMedia(user2Id, "hash-patch-blank-body");
        UUID mediaPostId = createPostViaApi(user2Token, Map.of(
                "body", "Caption ban đầu có ảnh",
                "mediaIds", List.of(mediaId)
        ));
        UUID sharePostId = createPostViaApi(user2Token, Map.of(
                "body", "Caption ban đầu khi chia sẻ",
                "sharedPostId", publicPostId.toString()
        ));

        clearRateLimitCaches();
        mockMvc.perform(patch("/api/v1/posts/{postId}", textOnlyPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"   \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"));

        clearRateLimitCaches();
        mockMvc.perform(patch("/api/v1/posts/{postId}", mediaPostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"   \"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value(nullValue()))
                .andExpect(jsonPath("$.contentRevision").value(2));

        clearRateLimitCaches();
        mockMvc.perform(patch("/api/v1/posts/{postId}", sharePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.body").value(nullValue()))
                .andExpect(jsonPath("$.sharedPost.id").value(publicPostId.toString()))
                .andExpect(jsonPath("$.contentRevision").value(2));
    }

    @Test
    void profanityMaskerOnFeedAndSharedPostPlusRedactionOnBlockAndGroupPrivacyFlip() throws Exception {
        UUID user3Id = createUser("user3", "user3@vikids.local", "User1234!", Role.USER);
        String user3Token = loginAndGetToken("user3", "User1234!");

        // user1 đăng bài gốc trong nhóm PUBLIC (chứa từ tục nặng + từ đa nghĩa lành mạnh)
        UUID flipGroupId = createGroup("CLB Đổi Quyền Riêng Tư", GroupPrivacy.PUBLIC, GroupStatus.ACTIVE, user1Id);
        addGroupMember(flipGroupId, user1Id, GroupRoleCode.OWNER, GroupMemberStatus.APPROVED);
        addGroupMember(flipGroupId, user2Id, GroupRoleCode.MEMBER, GroupMemberStatus.APPROVED);

        String origRaw = "Đm bài gốc có con chó ngoan nhưng không vcl đâu";
        String origMasked = "*** bài gốc có con chó ngoan nhưng không *** đâu";
        String shareRaw = "Đcm mình share lại bài này cho vui";
        String shareMasked = "*** mình share lại bài này cho vui";

        UUID origPostId = createPostViaApi(user1Token, Map.of(
                "body", origRaw,
                "groupId", flipGroupId.toString()
        ));
        UUID sharePostId = createPostViaApi(user2Token, Map.of(
                "body", shareRaw,
                "sharedPostId", origPostId.toString()
        ));

        // 1. GET /feed: che từ tục ở cả bài share lẫn sharedPost.body; rawBody chỉ trả cho tác giả bài share (user2)
        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].body", hasItem(shareMasked)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].rawBody", hasItem(shareRaw)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.available", hasItem(true)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.body", hasItem(origMasked)));

        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].body", hasItem(shareMasked)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].rawBody", hasItem(nullValue())))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.available", hasItem(true)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.body", hasItem(origMasked)));

        // 2. Khi user3 bị BLOCKED 2 chiều với tác giả bài gốc (user1): bài share của user2 vẫn hiện nhưng sharedPost bị redact
        insertFriendship(user1Id, user3Id, user1Id, "BLOCKED");
        clearAllCaches();

        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.available", hasItem(false)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.body", hasItem(nullValue())));

        mockMvc.perform(get("/api/v1/posts/{postId}", sharePostId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sharedPost.available").value(false))
                .andExpect(jsonPath("$.sharedPost.body").value(nullValue()));

        // Gỡ BLOCKED để kiểm thử tiếp nhánh đổi nhóm PUBLIC -> PRIVATE
        jdbcTemplate.execute("DELETE FROM friendships");
        clearAllCaches();

        // 3. Khi nhóm gốc đổi PUBLIC -> PRIVATE: người ngoài (user3 & Guest) thấy sharedPost bị redact; thành viên APPROVED (user2) vẫn xem được (đồng thời kiểm chứng batch anti-N+1)
        jdbcTemplate.update("UPDATE groups SET privacy = 'PRIVATE' WHERE id = ?", flipGroupId);
        clearAllCaches();

        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user3Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.available", hasItem(false)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.body", hasItem(nullValue())));

        mockMvc.perform(get("/api/v1/posts/{postId}", sharePostId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sharedPost.available").value(false))
                .andExpect(jsonPath("$.sharedPost.body").value(nullValue()));

        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.available", hasItem(true)))
                .andExpect(jsonPath("$.items[?(@.id == '" + sharePostId + "')].sharedPost.body", hasItem(origMasked)));
    }

    @Test
    void concurrentSingleUseMediaAttachmentAllowsExactlyOnePost() throws Exception {
        UUID mediaId = createMedia(user1Id, "hash-concurrent-single-use");
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            Future<Integer> req1 = executor.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/posts")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                                .header(PostController.HEADER_IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of(
                                        "body", "Yêu cầu đồng thời 1",
                                        "mediaIds", List.of(mediaId)
                                ))))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });
            Future<Integer> req2 = executor.submit(() -> {
                ready.countDown();
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/posts")
                                .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                                .header(PostController.HEADER_IDEMPOTENCY_KEY, UUID.randomUUID().toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of(
                                        "body", "Yêu cầu đồng thời 2",
                                        "mediaIds", List.of(mediaId)
                                ))))
                        .andReturn()
                        .getResponse()
                        .getStatus();
            });

            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();

            List<Integer> statuses = List.of(req1.get(15, TimeUnit.SECONDS), req2.get(15, TimeUnit.SECONDS));
            assertThat(statuses).containsExactlyInAnyOrder(201, 409);

            Integer postCount = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM posts WHERE author_id = ?", Integer.class, user1Id);
            assertThat(postCount).isEqualTo(1);
            UUID attachedPostId = jdbcTemplate.queryForObject(
                    "SELECT post_id FROM media_files WHERE id = ?", UUID.class, mediaId);
            assertThat(attachedPostId).isNotNull();
        } finally {
            executor.shutdownNow();
        }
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
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return UUID.fromString(json.get("id").asText());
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

    private void attachMediaToDirectMessage(UUID senderId, UUID recipientId, UUID mediaId) {
        UUID convId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO conversations (id, type, created_by, created_at) VALUES (?, 'DIRECT', ?, NOW())",
                convId, senderId
        );
        jdbcTemplate.update(
                "INSERT INTO conversation_participants (conversation_id, user_id, role_code, joined_at) VALUES (?, ?, 'MEMBER', NOW())",
                convId, senderId
        );
        jdbcTemplate.update(
                "INSERT INTO conversation_participants (conversation_id, user_id, role_code, joined_at) VALUES (?, ?, 'MEMBER', NOW())",
                convId, recipientId
        );
        jdbcTemplate.update(
                "INSERT INTO direct_messages (id, conversation_id, sender_id, media_id, body, created_at) VALUES (?, ?, ?, ?, 'Ảnh chat', NOW())",
                UUID.randomUUID(), convId, senderId, mediaId
        );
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
        // PostgreSQL so sánh UUID unsigned theo thứ tự từ điển (khác UUID.compareTo signed của Java)
        UUID low = userA.toString().compareTo(userB.toString()) < 0 ? userA : userB;
        UUID high = userA.toString().compareTo(userB.toString()) < 0 ? userB : userA;
        jdbcTemplate.update(
                "INSERT INTO friendships (user_low_id, user_high_id, requester_id, status, created_at, updated_at) VALUES (?, ?, ?, ?, NOW(), NOW())",
                low, high, requesterId, status
        );
    }

    private void cleanupDatabase() {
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
