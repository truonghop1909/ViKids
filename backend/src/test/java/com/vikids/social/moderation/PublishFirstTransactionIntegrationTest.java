package com.vikids.social.moderation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.audit.AuditService;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.GroupMemberStatus;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupRoleCode;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.ModerationJobOutcome;
import com.vikids.social.common.enums.ModerationJobStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.config.RequestIdFilter;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.group.entity.GroupMemberEntity;
import com.vikids.social.group.repository.GroupMemberRepository;
import com.vikids.social.group.repository.GroupRepository;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.moderation.service.ModerationJobEnqueueService;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class PublishFirstTransactionIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DevDataSeeder devDataSeeder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private GroupMemberRepository groupMemberRepository;

    @Autowired
    private ModerationJobRepository moderationJobRepository;

    @MockitoSpyBean
    private ModerationJobEnqueueService moderationJobEnqueueService;

    @MockitoSpyBean
    private AuditService auditService;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    private UUID user1Id;
    private UUID user2Id;
    private String user1Token;

    @BeforeEach
    void setUp() throws Exception {
        Mockito.reset(auditService, moderationJobEnqueueService);
        cleanupDatabase();
        clearAllCaches();
        devDataSeeder.seedDefaultAccounts();
        jdbcTemplate.execute("UPDATE users SET created_at = NOW() - INTERVAL '48 hours'");

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        user1Token = loginAndGetToken("user1", "User1234!");
    }

    @AfterEach
    void tearDown() {
        MDC.clear();
        Mockito.reset(auditService, moderationJobEnqueueService);
        cleanupDatabase();
        clearAllCaches();
    }

    // =========================================================================
    // 1. Create Post variants (text, media, share, group) — 100% Publish-First
    // =========================================================================

    @Test
    void createPostVariants_publishFirst_persistsPostJobWithRequestIdAndAuditAtomically() throws Exception {
        UUID mediaId = createMedia(user1Id, "sha-post-media-1");
        UUID groupId = createActiveGroupWithOwner("CLB Khoa học ViKids", user1Id);

        // 1a. Bài viết kèm ảnh
        UUID reqId1 = UUID.randomUUID();
        UUID postWithMediaId = createPost(
                Map.of("body", "Bài viết có ảnh Publish-First", "mediaIds", List.of(mediaId)),
                reqId1.toString()
        );
        assertPostJobAndAudit(postWithMediaId, 1, 1, reqId1, "POST_CREATED", null, "PUBLISHED");

        clearRateLimitCaches();

        // 1b. Bài chia sẻ bài viết gốc
        UUID reqId2 = UUID.randomUUID();
        UUID sharedPostId = createPost(
                Map.of("body", "Chia sẻ bài viết hay!", "sharedPostId", postWithMediaId.toString()),
                reqId2.toString()
        );
        assertPostJobAndAudit(sharedPostId, 1, 1, reqId2, "POST_CREATED", null, "PUBLISHED");

        clearRateLimitCaches();

        // 1c. Bài viết trong nhóm cộng đồng
        UUID reqId3 = UUID.randomUUID();
        UUID groupPostId = createPost(
                Map.of("body", "Bài đăng trong CLB Khoa học", "groupId", groupId.toString()),
                reqId3.toString()
        );
        assertPostJobAndAudit(groupPostId, 1, 1, reqId3, "POST_CREATED", null, "PUBLISHED");

        // Bảo đảm tuyệt đối không có bất kỳ bài nào ở PENDING_MODERATION
        Integer pendingCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM posts WHERE visibility_status = 'PENDING_MODERATION'",
                Integer.class
        );
        assertThat(pendingCount).isZero();
    }

    // =========================================================================
    // 2. Create Comment (root & reply) — 100% Publish-First
    // =========================================================================

    @Test
    void createCommentAndReply_publishFirst_persistsCommentJobWithRequestIdAndAuditAtomically() throws Exception {
        UUID postId = createPost(Map.of("body", "Bài gốc cho bình luận"), UUID.randomUUID().toString());

        UUID rootReqId = UUID.randomUUID();
        UUID rootCommentId = createComment(postId, Map.of("body", "Bình luận gốc đầu tiên"), rootReqId.toString());
        assertCommentJobAndAudit(rootCommentId, 1, 1, rootReqId, "COMMENT_CREATED", null, "PUBLISHED");

        UUID replyReqId = UUID.randomUUID();
        UUID replyCommentId = createComment(
                postId,
                Map.of("body", "Phản hồi bình luận gốc", "parentId", rootCommentId.toString()),
                replyReqId.toString()
        );
        assertCommentJobAndAudit(replyCommentId, 1, 1, replyReqId, "COMMENT_CREATED", null, "PUBLISHED");

        Integer pendingComments = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM comments WHERE visibility_status = 'PENDING_MODERATION'",
                Integer.class
        );
        assertThat(pendingComments).isZero();
    }

    // =========================================================================
    // 3. Cross-check DIRECT_MESSAGE (DIRECT & GROUP: text-only vs image — RULE-S07)
    // =========================================================================

    @Test
    void directMessage_textOnlySkipsJob_imageEnqueuesAtomicallyWithRequestId() throws Exception {
        insertAcceptedFriendship(user1Id, user2Id);
        UUID conversationId = createDirectConversation(user2Id);

        // 3a. Tin nhắn thuần văn bản ở hội thoại DIRECT -> PUBLISHED, tuyệt đối KHÔNG tạo moderation_jobs hay audit_logs (RULE-S07)
        MvcResult textMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Chào bạn, đi học về chưa?"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andReturn();

        UUID textMsgId = UUID.fromString(
                objectMapper.readTree(textMsgRes.getResponse().getContentAsString()).get("id").asText()
        );
        assertThat(moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                EntityType.DIRECT_MESSAGE.name(), textMsgId
        )).isEmpty();
        Integer directTextAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'DIRECT_MESSAGE' AND entity_id = ?",
                Integer.class,
                textMsgId
        );
        assertThat(directTextAuditCount).isZero();

        // 3b. Tin nhắn có ảnh ở hội thoại DIRECT -> PUBLISHED + 1 moderation_jobs (DIRECT_MESSAGE, QUEUED) + audit_logs
        UUID dmMediaId = createMedia(user1Id, "sha-dm-image-1");
        UUID imageMsgReqId = UUID.randomUUID();
        MvcResult imageMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, imageMsgReqId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Gửi ảnh bài tập nhóm",
                                "mediaId", dmMediaId.toString()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andReturn();

        UUID imageMsgId = UUID.fromString(
                objectMapper.readTree(imageMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        List<ModerationJobEntity> dmJobs = moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                EntityType.DIRECT_MESSAGE.name(), imageMsgId
        );
        assertThat(dmJobs).hasSize(1);
        ModerationJobEntity dmJob = dmJobs.getFirst();
        assertThat(dmJob.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(dmJob.getAttempts()).isZero();
        assertThat(dmJob.getContentRevision()).isEqualTo(1);
        assertThat(dmJob.getExpectedDecisionVersion()).isEqualTo(1);
        assertThat(dmJob.getRequestId()).isEqualTo(imageMsgReqId);

        Integer dmAuditCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM audit_logs
                WHERE entity_type = 'DIRECT_MESSAGE'
                  AND entity_id = ?
                  AND event_type = 'DIRECT_MESSAGE_IMAGE_CREATED'
                  AND after_visibility = 'PUBLISHED'
                """,
                Integer.class,
                imageMsgId
        );
        assertThat(dmAuditCount).isEqualTo(1);

        // 3c & 3d. Nhóm chat (type = GROUP): text thuần không tạo job/audit, ảnh tạo đủ ModerationJob (QUEUED) + AuditLog
        clearRateLimitCaches();
        UUID groupConversationId = createGroupConversation("Nhóm học tập ViKids", List.of(user2Id));

        MvcResult groupTextMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupConversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Chào cả nhóm học tập!"))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andReturn();

        UUID groupTextMsgId = UUID.fromString(
                objectMapper.readTree(groupTextMsgRes.getResponse().getContentAsString()).get("id").asText()
        );
        assertThat(moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                EntityType.DIRECT_MESSAGE.name(), groupTextMsgId
        )).isEmpty();
        Integer groupTextAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'DIRECT_MESSAGE' AND entity_id = ?",
                Integer.class,
                groupTextMsgId
        );
        assertThat(groupTextAuditCount).isZero();

        UUID groupMediaId = createMedia(user1Id, "sha-group-dm-image-1");
        UUID groupImageReqId = UUID.randomUUID();
        MvcResult groupImageMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupConversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, groupImageReqId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Gửi ảnh bài tập lên nhóm chat",
                                "mediaId", groupMediaId.toString()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"))
                .andReturn();

        UUID groupImageMsgId = UUID.fromString(
                objectMapper.readTree(groupImageMsgRes.getResponse().getContentAsString()).get("id").asText()
        );
        List<ModerationJobEntity> groupDmJobs = moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                EntityType.DIRECT_MESSAGE.name(), groupImageMsgId
        );
        assertThat(groupDmJobs).hasSize(1);
        ModerationJobEntity groupDmJob = groupDmJobs.getFirst();
        assertThat(groupDmJob.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(groupDmJob.getAttempts()).isZero();
        assertThat(groupDmJob.getContentRevision()).isEqualTo(1);
        assertThat(groupDmJob.getExpectedDecisionVersion()).isEqualTo(1);
        assertThat(groupDmJob.getRequestId()).isEqualTo(groupImageReqId);

        Integer groupDmAuditCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM audit_logs
                WHERE entity_type = 'DIRECT_MESSAGE'
                  AND entity_id = ?
                  AND event_type = 'DIRECT_MESSAGE_IMAGE_CREATED'
                  AND after_visibility = 'PUBLISHED'
                """,
                Integer.class,
                groupImageMsgId
        );
        assertThat(groupDmAuditCount).isEqualTo(1);
    }

    // =========================================================================
    // 4. PATCH on PUBLISHED_FLAGGED preserves status & matches decision_version
    // =========================================================================

    @Test
    void updatePostAndComment_onPublishedFlagged_preservesStatusAndMatchesDecisionVersion() throws Exception {
        UUID postId = createPost(Map.of("body", "Bài viết ban đầu"), UUID.randomUUID().toString());
        UUID commentId = createComment(postId, Map.of("body", "Bình luận ban đầu"), UUID.randomUUID().toString());

        // Mô phỏng trạng thái PUBLISHED_FLAGGED với decision_version = 2
        jdbcTemplate.update(
                "UPDATE posts SET visibility_status = 'PUBLISHED_FLAGGED', decision_version = 2 WHERE id = ?",
                postId
        );
        jdbcTemplate.update(
                "UPDATE comments SET visibility_status = 'PUBLISHED_FLAGGED', decision_version = 2 WHERE id = ?",
                commentId
        );
        clearRateLimitCaches();

        // PATCH Post đang PUBLISHED_FLAGGED -> giữ nguyên PUBLISHED_FLAGGED, rev = 2, expected_decision_version = 2
        UUID postPatchReqId = UUID.randomUUID();
        mockMvc.perform(patch("/api/v1/posts/{id}", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, postPatchReqId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bài viết đã sửa dịu nhẹ hơn"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED_FLAGGED"))
                .andExpect(jsonPath("$.contentRevision").value(2))
                .andExpect(jsonPath("$.decisionVersion").value(2));

        assertPostJobAndAudit(
                postId,
                2,
                2,
                postPatchReqId,
                "POST_UPDATED",
                "PUBLISHED_FLAGGED",
                "PUBLISHED_FLAGGED"
        );

        // PATCH Comment đang PUBLISHED_FLAGGED -> giữ nguyên PUBLISHED_FLAGGED, rev = 2, expected_decision_version = 2
        UUID commentPatchReqId = UUID.randomUUID();
        mockMvc.perform(patch("/api/v1/comments/{id}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, commentPatchReqId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bình luận đã sửa lịch sự hơn"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED_FLAGGED"))
                .andExpect(jsonPath("$.contentRevision").value(2))
                .andExpect(jsonPath("$.decisionVersion").value(2));

        assertCommentJobAndAudit(
                commentId,
                2,
                2,
                commentPatchReqId,
                "COMMENT_UPDATED",
                "PUBLISHED_FLAGGED",
                "PUBLISHED_FLAGGED"
        );

        // Cấm PATCH trên HELD_FOR_REVIEW / HIDDEN / DELETED_BY_AUTHOR -> 409 CONFLICT, không tạo thêm job/audit
        int postJobsBefore = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.POST.name(), postId).size();
        int commentJobsBefore = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.COMMENT.name(), commentId).size();
        int auditsBeforeBlockedPatch = countRows("audit_logs");

        for (VisibilityStatus blockedStatus : List.of(
                VisibilityStatus.HELD_FOR_REVIEW,
                VisibilityStatus.HIDDEN,
                VisibilityStatus.DELETED_BY_AUTHOR
        )) {
            jdbcTemplate.update("UPDATE posts SET visibility_status = ? WHERE id = ?", blockedStatus.name(), postId);
            jdbcTemplate.update("UPDATE comments SET visibility_status = ? WHERE id = ?", blockedStatus.name(), commentId);
            clearRateLimitCaches();

            mockMvc.perform(patch("/api/v1/posts/{id}", postId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("body", "Cố tình sửa khi đang " + blockedStatus))))
                    .andExpect(status().isConflict());

            mockMvc.perform(patch("/api/v1/comments/{id}", commentId)
                            .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of("body", "Cố tình sửa khi đang " + blockedStatus))))
                    .andExpect(status().isConflict());
        }

        assertThat(moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                EntityType.POST.name(), postId
        )).hasSize(postJobsBefore);
        assertThat(moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                EntityType.COMMENT.name(), commentId
        )).hasSize(commentJobsBefore);
        assertThat(countRows("audit_logs")).isEqualTo(auditsBeforeBlockedPatch);
    }

    // =========================================================================
    // 5. Supersede old QUEUED & RETRY_WAIT jobs, keep PROCESSING untouched
    // =========================================================================

    @Test
    void updatePostAndComment_supersedesQueuedAndRetryWait_leavesProcessingUntouched() throws Exception {
        UUID postId = createPost(Map.of("body", "Post rev 1"), UUID.randomUUID().toString());
        UUID commentId = createComment(postId, Map.of("body", "Comment rev 1"), UUID.randomUUID().toString());

        // --- POST ---
        // Rev 1 đang QUEUED -> PATCH lên rev 2: rev 1 chuyển SUCCEEDED / STALE_IGNORED
        clearRateLimitCaches();
        patchPost(postId, "Post rev 2");
        ModerationJobEntity postJobRev1 = findJobByRevision(EntityType.POST, postId, 1);
        ModerationJobEntity postJobRev2 = findJobByRevision(EntityType.POST, postId, 2);
        assertThat(postJobRev1.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(postJobRev1.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(postJobRev1.getNextRetryAt()).isNull();
        assertThat(postJobRev2.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());

        // Chuyển rev 2 sang RETRY_WAIT (kèm dấu vết claim_token/lease_until/next_retry_at) -> PATCH lên rev 3:
        // rev 2 chuyển SUCCEEDED / STALE_IGNORED và dọn sạch claim_token, lease_until, next_retry_at
        jdbcTemplate.update(
                """
                UPDATE moderation_jobs
                SET status = 'RETRY_WAIT',
                    attempts = 1,
                    claim_token = ?,
                    lease_until = NOW() - INTERVAL '5 seconds',
                    next_retry_at = NOW() + INTERVAL '15 seconds'
                WHERE id = ?
                """,
                UUID.randomUUID(),
                postJobRev2.getId()
        );
        clearRateLimitCaches();
        patchPost(postId, "Post rev 3");
        ModerationJobEntity reloadedPostRev2 = findJobByRevision(EntityType.POST, postId, 2);
        ModerationJobEntity postJobRev3 = findJobByRevision(EntityType.POST, postId, 3);
        assertThat(reloadedPostRev2.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedPostRev2.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(reloadedPostRev2.getClaimToken()).isNull();
        assertThat(reloadedPostRev2.getLeaseUntil()).isNull();
        assertThat(reloadedPostRev2.getNextRetryAt()).isNull();
        assertThat(postJobRev3.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());

        // Chuyển rev 3 sang PROCESSING (có claim_token + lease_until) -> PATCH lên rev 4: rev 3 KHÔNG bị đụng vào
        UUID postClaimToken = UUID.randomUUID();
        jdbcTemplate.update(
                "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = NOW() + INTERVAL '60 seconds' WHERE id = ?",
                postClaimToken,
                postJobRev3.getId()
        );
        clearRateLimitCaches();
        patchPost(postId, "Post rev 4");
        ModerationJobEntity reloadedPostRev3 = findJobByRevision(EntityType.POST, postId, 3);
        ModerationJobEntity postJobRev4 = findJobByRevision(EntityType.POST, postId, 4);
        assertThat(reloadedPostRev3.getStatus()).isEqualTo(ModerationJobStatus.PROCESSING.name());
        assertThat(reloadedPostRev3.getOutcome()).isNull();
        assertThat(reloadedPostRev3.getClaimToken()).isEqualTo(postClaimToken);
        assertThat(reloadedPostRev3.getLeaseUntil()).isNotNull();
        assertThat(postJobRev4.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());

        // --- COMMENT ---
        // Rev 1 đang QUEUED -> PATCH lên rev 2
        clearRateLimitCaches();
        patchComment(commentId, "Comment rev 2");
        ModerationJobEntity cmtJobRev1 = findJobByRevision(EntityType.COMMENT, commentId, 1);
        ModerationJobEntity cmtJobRev2 = findJobByRevision(EntityType.COMMENT, commentId, 2);
        assertThat(cmtJobRev1.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(cmtJobRev1.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(cmtJobRev2.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());

        // Chuyển rev 2 sang RETRY_WAIT (kèm dấu vết claim_token/lease_until) -> PATCH lên rev 3
        jdbcTemplate.update(
                """
                UPDATE moderation_jobs
                SET status = 'RETRY_WAIT',
                    attempts = 2,
                    claim_token = ?,
                    lease_until = NOW() - INTERVAL '5 seconds',
                    next_retry_at = NOW() + INTERVAL '30 seconds'
                WHERE id = ?
                """,
                UUID.randomUUID(),
                cmtJobRev2.getId()
        );
        clearRateLimitCaches();
        patchComment(commentId, "Comment rev 3");
        ModerationJobEntity reloadedCmtRev2 = findJobByRevision(EntityType.COMMENT, commentId, 2);
        ModerationJobEntity cmtJobRev3 = findJobByRevision(EntityType.COMMENT, commentId, 3);
        assertThat(reloadedCmtRev2.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedCmtRev2.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(reloadedCmtRev2.getClaimToken()).isNull();
        assertThat(reloadedCmtRev2.getLeaseUntil()).isNull();
        assertThat(reloadedCmtRev2.getNextRetryAt()).isNull();
        assertThat(cmtJobRev3.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());

        // Chuyển rev 3 sang PROCESSING -> PATCH lên rev 4: giữ nguyên PROCESSING
        UUID cmtClaimToken = UUID.randomUUID();
        jdbcTemplate.update(
                "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = NOW() + INTERVAL '60 seconds' WHERE id = ?",
                cmtClaimToken,
                cmtJobRev3.getId()
        );
        clearRateLimitCaches();
        patchComment(commentId, "Comment rev 4");
        ModerationJobEntity reloadedCmtRev3 = findJobByRevision(EntityType.COMMENT, commentId, 3);
        ModerationJobEntity cmtJobRev4 = findJobByRevision(EntityType.COMMENT, commentId, 4);
        assertThat(reloadedCmtRev3.getStatus()).isEqualTo(ModerationJobStatus.PROCESSING.name());
        assertThat(reloadedCmtRev3.getOutcome()).isNull();
        assertThat(reloadedCmtRev3.getClaimToken()).isEqualTo(cmtClaimToken);
        assertThat(cmtJobRev4.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
    }

    // =========================================================================
    // 6. X-Request-Id fallback, collision safety & uq_jobs_active_revision guard
    // =========================================================================

    @Test
    void enqueueService_requestIdFallbackCollisionSafetyAndIdempotentActiveRevisionGuard() throws Exception {
        // 6a. X-Request-Id không phải UUID -> fallback sang UUID hợp lệ
        UUID postId1 = createPost(Map.of("body", "Bài test non-UUID request id"), "req-custom-trace-01");
        ModerationJobEntity job1 = findJobByRevision(EntityType.POST, postId1, 1);
        assertThat(job1.getRequestId()).isNotNull();

        clearRateLimitCaches();

        // 6b. Gửi trùng đúng UUID đã tồn tại trong moderation_jobs.request_id -> sinh UUID mới, không lỗi unique
        UUID sharedReqId = UUID.randomUUID();
        UUID postId2 = createPost(Map.of("body", "Bài 1 dùng sharedReqId"), sharedReqId.toString());
        clearRateLimitCaches();
        UUID postId3 = createPost(Map.of("body", "Bài 2 cũng gửi sharedReqId"), sharedReqId.toString());

        ModerationJobEntity job2 = findJobByRevision(EntityType.POST, postId2, 1);
        ModerationJobEntity job3 = findJobByRevision(EntityType.POST, postId3, 1);
        assertThat(job2.getRequestId()).isEqualTo(sharedReqId);
        assertThat(job3.getRequestId()).isNotNull().isNotEqualTo(sharedReqId);

        // 6c. Bảo vệ idempotent theo uq_jobs_active_revision: gọi enqueue 2 lần cho cùng (POST, postId2, rev=1) -> trả lại job cũ
        ModerationJobEntity reEnqueued = transactionTemplate.execute(status ->
                moderationJobEnqueueService.enqueueForContent(
                        EntityType.POST,
                        postId2,
                        1,
                        1,
                        null,
                        OffsetDateTime.now(ZoneOffset.UTC)
                )
        );
        assertThat(reEnqueued).isNotNull();
        assertThat(reEnqueued.getId()).isEqualTo(job2.getId());
        assertThat(moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                EntityType.POST.name(), postId2
        )).hasSize(1);

        // 6d. Propagation.MANDATORY: gọi ngoài transaction phải fail-fast
        assertThatThrownBy(() -> moderationJobEnqueueService.enqueueForContent(
                EntityType.POST,
                postId2,
                1,
                1,
                null,
                OffsetDateTime.now(ZoneOffset.UTC)
        )).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> moderationJobEnqueueService.supersedePendingJobsForRemovedContent(
                EntityType.POST,
                postId2,
                1,
                OffsetDateTime.now(ZoneOffset.UTC)
        )).isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void concurrentCreatePost_withDuplicateRequestId_recoversViaSavepointAndProducesDistinctJobRequestIds() throws Exception {
        UUID duplicateRequestId = UUID.randomUUID();
        CyclicBarrier enqueueBarrier = new CyclicBarrier(2);

        // Đồng bộ 2 luồng vào đúng thời điểm enqueueForPost để kích hoạt trực tiếp cửa sổ TOCTOU trên uq_jobs_request_id
        transactionTemplate.executeWithoutResult(status ->
                doAnswer(invocation -> {
                    enqueueBarrier.await(5, TimeUnit.SECONDS);
                    return invocation.callRealMethod();
                }).when(moderationJobEnqueueService).enqueueForPost(any(), any())
        );

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch start = new CountDownLatch(1);
            Future<MvcResult> req1 = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/posts")
                                .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                .header(RequestIdFilter.HEADER_REQUEST_ID, duplicateRequestId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of(
                                        "body", "Bài viết song song A trùng X-Request-Id"
                                ))))
                        .andReturn();
            });
            Future<MvcResult> req2 = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(post("/api/v1/posts")
                                .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                .header(RequestIdFilter.HEADER_REQUEST_ID, duplicateRequestId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of(
                                        "body", "Bài viết song song B trùng X-Request-Id"
                                ))))
                        .andReturn();
            });
            start.countDown();

            MvcResult res1 = req1.get(15, TimeUnit.SECONDS);
            MvcResult res2 = req2.get(15, TimeUnit.SECONDS);

            assertThat(res1.getResponse().getStatus()).isEqualTo(201);
            assertThat(res2.getResponse().getStatus()).isEqualTo(201);

            UUID postId1 = UUID.fromString(objectMapper.readTree(res1.getResponse().getContentAsString()).get("id").asText());
            UUID postId2 = UUID.fromString(objectMapper.readTree(res2.getResponse().getContentAsString()).get("id").asText());
            assertThat(postId1).isNotEqualTo(postId2);

            ModerationJobEntity job1 = findJobByRevision(EntityType.POST, postId1, 1);
            ModerationJobEntity job2 = findJobByRevision(EntityType.POST, postId2, 1);
            assertThat(job1.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
            assertThat(job2.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
            assertThat(job1.getRequestId()).isNotNull();
            assertThat(job2.getRequestId()).isNotNull();
            assertThat(job1.getRequestId()).isNotEqualTo(job2.getRequestId());
            assertThat(Set.of(job1.getRequestId(), job2.getRequestId())).contains(duplicateRequestId);

            assertAuditExists(EntityType.POST, postId1, 1, 1, "POST_CREATED", null, "PUBLISHED");
            assertAuditExists(EntityType.POST, postId2, 1, 1, "POST_CREATED", null, "PUBLISHED");
        } finally {
            Mockito.reset(moderationJobEnqueueService);
            pool.shutdownNow();
        }
    }

    // =========================================================================
    // 7. Rollback atomicity (3 bảng: Entity + ModerationJob + AuditLog)
    // =========================================================================

    @Test
    void rollbackAtomicity_whenAuditOrEnqueueFails_rollsBackAllThreeTables() throws Exception {
        // 7a. Create Post (có ảnh) khi AuditService lỗi -> rollback hoàn toàn 3 bảng + giữ media_files.post_id = NULL
        UUID mediaId = createMedia(user1Id, "sha-rollback-post-media");
        doThrow(new RuntimeException("Simulated audit failure on createPost"))
                .when(auditService)
                .record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Bài viết phải rollback hoàn toàn",
                                "mediaIds", List.of(mediaId.toString())
                        ))))
                .andExpect(status().isInternalServerError());

        assertThat(countRows("posts")).isZero();
        assertThat(countRows("moderation_jobs")).isZero();
        assertThat(countRows("audit_logs")).isZero();
        UUID attachedPostId = jdbcTemplate.queryForObject(
                "SELECT post_id FROM media_files WHERE id = ?", UUID.class, mediaId
        );
        assertThat(attachedPostId).isNull();

        Mockito.reset(auditService);
        clearRateLimitCaches();

        // 7b. Create Post khi ModerationJobEnqueueService lỗi -> rollback hoàn toàn 3 bảng
        // Đăng ký stub trong transaction vì bean proxy mang @Transactional(propagation = MANDATORY)
        transactionTemplate.executeWithoutResult(status ->
                doThrow(new RuntimeException("Simulated enqueue failure on createPost"))
                        .when(moderationJobEnqueueService)
                        .enqueueForPost(any(), any())
        );

        mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bài viết lỗi enqueue"))))
                .andExpect(status().isInternalServerError());

        assertThat(countRows("posts")).isZero();
        assertThat(countRows("moderation_jobs")).isZero();
        assertThat(countRows("audit_logs")).isZero();

        Mockito.reset(moderationJobEnqueueService);
        clearRateLimitCaches();

        // Tạo 1 bài viết & 1 bình luận sạch làm nền để kiểm thử rollback cho PATCH và createComment
        UUID postId = createPost(Map.of("body", "Nội dung gốc trước PATCH"), UUID.randomUUID().toString());
        UUID commentId = createComment(postId, Map.of("body", "Bình luận gốc trước PATCH"), UUID.randomUUID().toString());

        // 7c. Update Post khi AuditService lỗi -> rollback body/revision, job rev 1 vẫn QUEUED (không bị supersede)
        doThrow(new RuntimeException("Simulated audit failure on updatePost"))
                .when(auditService)
                .record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        clearRateLimitCaches();
        mockMvc.perform(patch("/api/v1/posts/{id}", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Nội dung PATCH phải rollback"))))
                .andExpect(status().isInternalServerError());

        Map<String, Object> postRow = jdbcTemplate.queryForMap(
                "SELECT body, content_revision FROM posts WHERE id = ?", postId
        );
        assertThat(postRow.get("body")).isEqualTo("Nội dung gốc trước PATCH");
        assertThat(postRow.get("content_revision")).isEqualTo(1);
        List<ModerationJobEntity> postJobs = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.POST.name(), postId);
        assertThat(postJobs).hasSize(1);
        assertThat(postJobs.getFirst().getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(postJobs.getFirst().getOutcome()).isNull();

        // 7d. Create Comment khi AuditService lỗi -> không sinh comment hay job mồ côi
        int commentsBefore = countRows("comments");
        int jobsBefore = countRows("moderation_jobs");
        int auditsBefore = countRows("audit_logs");

        clearRateLimitCaches();
        mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Comment mới phải rollback"))))
                .andExpect(status().isInternalServerError());

        assertThat(countRows("comments")).isEqualTo(commentsBefore);
        assertThat(countRows("moderation_jobs")).isEqualTo(jobsBefore);
        assertThat(countRows("audit_logs")).isEqualTo(auditsBefore);

        // 7e. Update Comment khi AuditService lỗi -> rollback body/revision, job rev 1 vẫn QUEUED
        clearRateLimitCaches();
        mockMvc.perform(patch("/api/v1/comments/{id}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "PATCH comment phải rollback"))))
                .andExpect(status().isInternalServerError());

        Map<String, Object> commentRow = jdbcTemplate.queryForMap(
                "SELECT body, content_revision FROM comments WHERE id = ?", commentId
        );
        assertThat(commentRow.get("body")).isEqualTo("Bình luận gốc trước PATCH");
        assertThat(commentRow.get("content_revision")).isEqualTo(1);
        List<ModerationJobEntity> commentJobs = moderationJobRepository
                .findByEntityTypeAndEntityIdOrderByCreatedAtDesc(EntityType.COMMENT.name(), commentId);
        assertThat(commentJobs).hasSize(1);
        assertThat(commentJobs.getFirst().getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(commentJobs.getFirst().getOutcome()).isNull();

        // 7f. Send Direct Message có ảnh khi AuditService lỗi -> rollback hoàn toàn 3 bảng & giữ ảnh chưa bị gắn
        Mockito.reset(auditService);
        insertAcceptedFriendship(user1Id, user2Id);
        UUID conversationId = createDirectConversation(user2Id);
        UUID dmMediaId = createMedia(user1Id, "sha-rollback-dm-media");

        int dmsBefore = countRows("direct_messages");
        int jobsBeforeDm = countRows("moderation_jobs");
        int auditsBeforeDm = countRows("audit_logs");

        doThrow(new RuntimeException("Simulated audit failure on sendMessage"))
                .when(auditService)
                .record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Ảnh chat phải rollback",
                                "mediaId", dmMediaId.toString()
                        ))))
                .andExpect(status().isInternalServerError());

        assertThat(countRows("direct_messages")).isEqualTo(dmsBefore);
        assertThat(countRows("moderation_jobs")).isEqualTo(jobsBeforeDm);
        assertThat(countRows("audit_logs")).isEqualTo(auditsBeforeDm);
        Integer attachedDmCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM direct_messages WHERE media_id = ?",
                Integer.class,
                dmMediaId
        );
        assertThat(attachedDmCount).isZero();

        // Xác minh ảnh dmMediaId vẫn khả dụng và có thể gửi lại thành công sau khi rollback
        Mockito.reset(auditService);
        clearRateLimitCaches();
        mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Gửi lại ảnh chat sau rollback",
                                "mediaId", dmMediaId.toString()
                        ))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value("PUBLISHED"));

        Integer attachedDmAfterRetry = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM direct_messages WHERE media_id = ?",
                Integer.class,
                dmMediaId
        );
        assertThat(attachedDmAfterRetry).isEqualTo(1);

        // 7g. Delete Post khi AuditService lỗi -> rollback hoàn toàn cả visibility_status lẫn supersede job (job vẫn QUEUED)
        doThrow(new RuntimeException("Simulated audit failure on deletePost"))
                .when(auditService)
                .record(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        mockMvc.perform(delete("/api/v1/posts/{id}", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isInternalServerError());

        Map<String, Object> postAfterFailedDelete = jdbcTemplate.queryForMap(
                "SELECT visibility_status, decision_version FROM posts WHERE id = ?", postId
        );
        assertThat(postAfterFailedDelete.get("visibility_status")).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(postAfterFailedDelete.get("decision_version")).isEqualTo(1);
        ModerationJobEntity postJobAfterFailedDelete = findJobByRevision(EntityType.POST, postId, 1);
        assertThat(postJobAfterFailedDelete.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(postJobAfterFailedDelete.getOutcome()).isNull();

        // 7h. Delete Comment khi AuditService lỗi -> rollback hoàn toàn cả visibility_status lẫn supersede job (job vẫn QUEUED)
        mockMvc.perform(delete("/api/v1/comments/{id}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isInternalServerError());

        Map<String, Object> commentAfterFailedDelete = jdbcTemplate.queryForMap(
                "SELECT visibility_status, decision_version FROM comments WHERE id = ?", commentId
        );
        assertThat(commentAfterFailedDelete.get("visibility_status")).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(commentAfterFailedDelete.get("decision_version")).isEqualTo(1);
        ModerationJobEntity commentJobAfterFailedDelete = findJobByRevision(EntityType.COMMENT, commentId, 1);
        assertThat(commentJobAfterFailedDelete.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(commentJobAfterFailedDelete.getOutcome()).isNull();
    }

    @Test
    void deletePostAndComment_supersedesQueuedAndRetryWait_leavesProcessingUntouched() throws Exception {
        // --- POST: QUEUED ---
        UUID queuedPostId = createPost(Map.of("body", "Post delete QUEUED"), UUID.randomUUID().toString());
        mockMvc.perform(delete("/api/v1/posts/{id}", queuedPostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        ModerationJobEntity queuedPostJob = findJobByRevision(EntityType.POST, queuedPostId, 1);
        assertThat(queuedPostJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(queuedPostJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(queuedPostJob.getClaimToken()).isNull();
        assertThat(queuedPostJob.getLeaseUntil()).isNull();
        assertThat(queuedPostJob.getNextRetryAt()).isNull();

        // --- POST: RETRY_WAIT (kèm claim_token/lease_until/next_retry_at) ---
        clearRateLimitCaches();
        UUID retryPostId = createPost(Map.of("body", "Post delete RETRY_WAIT"), UUID.randomUUID().toString());
        ModerationJobEntity retryPostJob = findJobByRevision(EntityType.POST, retryPostId, 1);
        jdbcTemplate.update(
                """
                UPDATE moderation_jobs
                SET status = 'RETRY_WAIT',
                    attempts = 1,
                    claim_token = ?,
                    lease_until = NOW() - INTERVAL '5 seconds',
                    next_retry_at = NOW() + INTERVAL '15 seconds'
                WHERE id = ?
                """,
                UUID.randomUUID(),
                retryPostJob.getId()
        );
        mockMvc.perform(delete("/api/v1/posts/{id}", retryPostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        ModerationJobEntity reloadedRetryPostJob = findJobByRevision(EntityType.POST, retryPostId, 1);
        assertThat(reloadedRetryPostJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedRetryPostJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(reloadedRetryPostJob.getClaimToken()).isNull();
        assertThat(reloadedRetryPostJob.getLeaseUntil()).isNull();
        assertThat(reloadedRetryPostJob.getNextRetryAt()).isNull();

        // --- POST: PROCESSING giữ nguyên trong khi rev 2 QUEUED chuyển STALE_IGNORED ---
        clearRateLimitCaches();
        UUID processingPostId = createPost(Map.of("body", "Post delete PROCESSING rev 1"), UUID.randomUUID().toString());
        ModerationJobEntity procPostRev1 = findJobByRevision(EntityType.POST, processingPostId, 1);
        UUID postClaimToken = UUID.randomUUID();
        jdbcTemplate.update(
                "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = NOW() + INTERVAL '60 seconds' WHERE id = ?",
                postClaimToken,
                procPostRev1.getId()
        );
        clearRateLimitCaches();
        patchPost(processingPostId, "Post delete PROCESSING rev 2");

        mockMvc.perform(delete("/api/v1/posts/{id}", processingPostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        ModerationJobEntity reloadedProcPostRev1 = findJobByRevision(EntityType.POST, processingPostId, 1);
        ModerationJobEntity reloadedProcPostRev2 = findJobByRevision(EntityType.POST, processingPostId, 2);
        assertThat(reloadedProcPostRev1.getStatus()).isEqualTo(ModerationJobStatus.PROCESSING.name());
        assertThat(reloadedProcPostRev1.getOutcome()).isNull();
        assertThat(reloadedProcPostRev1.getClaimToken()).isEqualTo(postClaimToken);
        assertThat(reloadedProcPostRev1.getLeaseUntil()).isNotNull();
        assertThat(reloadedProcPostRev2.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedProcPostRev2.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());

        // --- COMMENT: QUEUED, RETRY_WAIT và PROCESSING ---
        clearRateLimitCaches();
        UUID hostPostId = createPost(Map.of("body", "Bài chứa bình luận test delete"), UUID.randomUUID().toString());

        UUID queuedCommentId = createComment(hostPostId, Map.of("body", "Comment delete QUEUED"), UUID.randomUUID().toString());
        mockMvc.perform(delete("/api/v1/comments/{id}", queuedCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());
        ModerationJobEntity queuedCmtJob = findJobByRevision(EntityType.COMMENT, queuedCommentId, 1);
        assertThat(queuedCmtJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(queuedCmtJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());

        clearRateLimitCaches();
        UUID retryCommentId = createComment(hostPostId, Map.of("body", "Comment delete RETRY_WAIT"), UUID.randomUUID().toString());
        ModerationJobEntity retryCmtJob = findJobByRevision(EntityType.COMMENT, retryCommentId, 1);
        jdbcTemplate.update(
                """
                UPDATE moderation_jobs
                SET status = 'RETRY_WAIT',
                    attempts = 2,
                    claim_token = ?,
                    lease_until = NOW() - INTERVAL '5 seconds',
                    next_retry_at = NOW() + INTERVAL '30 seconds'
                WHERE id = ?
                """,
                UUID.randomUUID(),
                retryCmtJob.getId()
        );
        mockMvc.perform(delete("/api/v1/comments/{id}", retryCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());
        ModerationJobEntity reloadedRetryCmtJob = findJobByRevision(EntityType.COMMENT, retryCommentId, 1);
        assertThat(reloadedRetryCmtJob.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedRetryCmtJob.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(reloadedRetryCmtJob.getClaimToken()).isNull();
        assertThat(reloadedRetryCmtJob.getLeaseUntil()).isNull();
        assertThat(reloadedRetryCmtJob.getNextRetryAt()).isNull();

        clearRateLimitCaches();
        UUID processingCommentId = createComment(hostPostId, Map.of("body", "Comment delete PROCESSING rev 1"), UUID.randomUUID().toString());
        ModerationJobEntity procCmtRev1 = findJobByRevision(EntityType.COMMENT, processingCommentId, 1);
        UUID cmtClaimToken = UUID.randomUUID();
        jdbcTemplate.update(
                "UPDATE moderation_jobs SET status = 'PROCESSING', claim_token = ?, lease_until = NOW() + INTERVAL '60 seconds' WHERE id = ?",
                cmtClaimToken,
                procCmtRev1.getId()
        );
        clearRateLimitCaches();
        patchComment(processingCommentId, "Comment delete PROCESSING rev 2");

        mockMvc.perform(delete("/api/v1/comments/{id}", processingCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        ModerationJobEntity reloadedProcCmtRev1 = findJobByRevision(EntityType.COMMENT, processingCommentId, 1);
        ModerationJobEntity reloadedProcCmtRev2 = findJobByRevision(EntityType.COMMENT, processingCommentId, 2);
        assertThat(reloadedProcCmtRev1.getStatus()).isEqualTo(ModerationJobStatus.PROCESSING.name());
        assertThat(reloadedProcCmtRev1.getOutcome()).isNull();
        assertThat(reloadedProcCmtRev1.getClaimToken()).isEqualTo(cmtClaimToken);
        assertThat(reloadedProcCmtRev1.getLeaseUntil()).isNotNull();
        assertThat(reloadedProcCmtRev2.getStatus()).isEqualTo(ModerationJobStatus.SUCCEEDED.name());
        assertThat(reloadedProcCmtRev2.getOutcome()).isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());

        // --- GROUP OWNER HIDE (HIDDEN): cũng supersede job QUEUED của bài viết và bình luận thành viên ---
        clearRateLimitCaches();
        UUID groupId = createActiveGroupWithOwner("CLB Văn học ViKids", user1Id);
        groupMemberRepository.saveAndFlush(new GroupMemberEntity(
                groupId, user2Id, GroupRoleCode.MEMBER.name(), GroupMemberStatus.APPROVED.name(), OffsetDateTime.now(ZoneOffset.UTC)
        ));
        String user2Token = loginAndGetToken("user2", "User1234!");

        MvcResult memberPostRes = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Bài viết thành viên bị chủ nhóm ẩn",
                                "groupId", groupId.toString()
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID memberPostId = UUID.fromString(
                objectMapper.readTree(memberPostRes.getResponse().getContentAsString()).get("id").asText()
        );

        MvcResult memberCommentRes = mockMvc.perform(post("/api/v1/posts/{postId}/comments", memberPostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bình luận thành viên bị chủ nhóm ẩn"))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID memberCommentId = UUID.fromString(
                objectMapper.readTree(memberCommentRes.getResponse().getContentAsString()).get("id").asText()
        );

        mockMvc.perform(delete("/api/v1/comments/{id}", memberCommentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());
        mockMvc.perform(delete("/api/v1/posts/{id}", memberPostId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isNoContent());

        assertThat(findJobByRevision(EntityType.COMMENT, memberCommentId, 1).getOutcome())
                .isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
        assertThat(findJobByRevision(EntityType.POST, memberPostId, 1).getOutcome())
                .isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
    }

    // =========================================================================
    // 8. Concurrent PATCH serialized by PESSIMISTIC_WRITE (findByIdForUpdate)
    // =========================================================================

    @Test
    void concurrentPatch_serializedByPessimisticWrite_preventsLostUpdateAndUniqueJobCollision() throws Exception {
        UUID postId = createPost(Map.of("body", "Post concurrent rev 1"), UUID.randomUUID().toString());
        UUID commentId = createComment(postId, Map.of("body", "Comment concurrent rev 1"), UUID.randomUUID().toString());
        clearRateLimitCaches();

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            // 8a. 2 PATCH đồng thời trên cùng 1 Post
            CountDownLatch postStart = new CountDownLatch(1);
            Future<Integer> postPatch1 = pool.submit(() -> {
                postStart.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(patch("/api/v1/posts/{id}", postId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("body", "Post concurrent edit A"))))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> postPatch2 = pool.submit(() -> {
                postStart.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(patch("/api/v1/posts/{id}", postId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("body", "Post concurrent edit B"))))
                        .andReturn().getResponse().getStatus();
            });
            postStart.countDown();

            assertThat(postPatch1.get(10, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(postPatch2.get(10, TimeUnit.SECONDS)).isEqualTo(200);

            Integer finalPostRev = jdbcTemplate.queryForObject(
                    "SELECT content_revision FROM posts WHERE id = ?", Integer.class, postId
            );
            assertThat(finalPostRev).isEqualTo(3);
            assertThat(findJobByRevision(EntityType.POST, postId, 1).getOutcome())
                    .isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
            assertThat(findJobByRevision(EntityType.POST, postId, 2).getOutcome())
                    .isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
            assertThat(findJobByRevision(EntityType.POST, postId, 3).getStatus())
                    .isEqualTo(ModerationJobStatus.QUEUED.name());
            assertAuditExists(EntityType.POST, postId, 2, 1, "POST_UPDATED", "PUBLISHED", "PUBLISHED");
            assertAuditExists(EntityType.POST, postId, 3, 1, "POST_UPDATED", "PUBLISHED", "PUBLISHED");

            clearRateLimitCaches();

            // 8b. 2 PATCH đồng thời trên cùng 1 Comment
            CountDownLatch commentStart = new CountDownLatch(1);
            Future<Integer> cmtPatch1 = pool.submit(() -> {
                commentStart.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(patch("/api/v1/comments/{id}", commentId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("body", "Comment concurrent edit A"))))
                        .andReturn().getResponse().getStatus();
            });
            Future<Integer> cmtPatch2 = pool.submit(() -> {
                commentStart.await(5, TimeUnit.SECONDS);
                return mockMvc.perform(patch("/api/v1/comments/{id}", commentId)
                                .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(Map.of("body", "Comment concurrent edit B"))))
                        .andReturn().getResponse().getStatus();
            });
            commentStart.countDown();

            assertThat(cmtPatch1.get(10, TimeUnit.SECONDS)).isEqualTo(200);
            assertThat(cmtPatch2.get(10, TimeUnit.SECONDS)).isEqualTo(200);

            Integer finalCommentRev = jdbcTemplate.queryForObject(
                    "SELECT content_revision FROM comments WHERE id = ?", Integer.class, commentId
            );
            assertThat(finalCommentRev).isEqualTo(3);
            assertThat(findJobByRevision(EntityType.COMMENT, commentId, 1).getOutcome())
                    .isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
            assertThat(findJobByRevision(EntityType.COMMENT, commentId, 2).getOutcome())
                    .isEqualTo(ModerationJobOutcome.STALE_IGNORED.name());
            assertThat(findJobByRevision(EntityType.COMMENT, commentId, 3).getStatus())
                    .isEqualTo(ModerationJobStatus.QUEUED.name());
            assertAuditExists(EntityType.COMMENT, commentId, 2, 1, "COMMENT_UPDATED", "PUBLISHED", "PUBLISHED");
            assertAuditExists(EntityType.COMMENT, commentId, 3, 1, "COMMENT_UPDATED", "PUBLISHED", "PUBLISHED");
        } finally {
            pool.shutdownNow();
        }
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private UUID createPost(Map<String, Object> body, String requestId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, requestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value(VisibilityStatus.PUBLISHED.name()))
                .andExpect(jsonPath("$.reviewStatus").value("NOT_REQUIRED"))
                .andExpect(jsonPath("$.contentRevision").value(1))
                .andExpect(jsonPath("$.decisionVersion").value(1))
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void patchPost(UUID postId, String newBody) throws Exception {
        mockMvc.perform(patch("/api/v1/posts/{id}", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", newBody))))
                .andExpect(status().isOk());
    }

    private UUID createComment(UUID postId, Map<String, Object> body, String requestId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/posts/{postId}/comments", postId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .header(RequestIdFilter.HEADER_REQUEST_ID, requestId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.visibilityStatus").value(VisibilityStatus.PUBLISHED.name()))
                .andExpect(jsonPath("$.reviewStatus").value("NOT_REQUIRED"))
                .andExpect(jsonPath("$.contentRevision").value(1))
                .andExpect(jsonPath("$.decisionVersion").value(1))
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private void patchComment(UUID commentId, String newBody) throws Exception {
        mockMvc.perform(patch("/api/v1/comments/{id}", commentId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", newBody))))
                .andExpect(status().isOk());
    }

    private void assertPostJobAndAudit(
            UUID postId,
            int expectedRevision,
            int expectedDecisionVersion,
            UUID expectedRequestId,
            String eventType,
            String beforeVisibility,
            String afterVisibility
    ) {
        ModerationJobEntity job = findJobByRevision(EntityType.POST, postId, expectedRevision);
        assertThat(job.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(job.getAttempts()).isZero();
        assertThat(job.getExpectedDecisionVersion()).isEqualTo(expectedDecisionVersion);
        assertThat(job.getRequestId()).isEqualTo(expectedRequestId);

        assertAuditExists(EntityType.POST, postId, expectedRevision, expectedDecisionVersion, eventType, beforeVisibility, afterVisibility);
    }

    private void assertCommentJobAndAudit(
            UUID commentId,
            int expectedRevision,
            int expectedDecisionVersion,
            UUID expectedRequestId,
            String eventType,
            String beforeVisibility,
            String afterVisibility
    ) {
        ModerationJobEntity job = findJobByRevision(EntityType.COMMENT, commentId, expectedRevision);
        assertThat(job.getStatus()).isEqualTo(ModerationJobStatus.QUEUED.name());
        assertThat(job.getAttempts()).isZero();
        assertThat(job.getExpectedDecisionVersion()).isEqualTo(expectedDecisionVersion);
        assertThat(job.getRequestId()).isEqualTo(expectedRequestId);

        assertAuditExists(EntityType.COMMENT, commentId, expectedRevision, expectedDecisionVersion, eventType, beforeVisibility, afterVisibility);
    }

    private void assertAuditExists(
            EntityType entityType,
            UUID entityId,
            int expectedRevision,
            int expectedDecisionVersion,
            String eventType,
            String beforeVisibility,
            String afterVisibility
    ) {
        List<Map<String, Object>> logs = jdbcTemplate.queryForList(
                """
                SELECT event_type, reason, before_visibility, after_visibility, content_revision, decision_version
                FROM audit_logs
                WHERE entity_type = ?
                  AND entity_id = ?
                  AND event_type = ?
                  AND content_revision = ?
                """,
                entityType.name(),
                entityId,
                eventType,
                expectedRevision
        );
        assertThat(logs).hasSize(1);
        Map<String, Object> row = logs.getFirst();
        assertThat((String) row.get("reason")).isNotBlank();
        assertThat(row.get("before_visibility")).isEqualTo(beforeVisibility);
        assertThat(row.get("after_visibility")).isEqualTo(afterVisibility);
        assertThat(row.get("decision_version")).isEqualTo(expectedDecisionVersion);
    }

    private ModerationJobEntity findJobByRevision(EntityType entityType, UUID entityId, int revision) {
        return moderationJobRepository.findByEntityTypeAndEntityIdOrderByCreatedAtDesc(entityType.name(), entityId)
                .stream()
                .filter(j -> j.getContentRevision() == revision)
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "Không tìm thấy ModerationJob cho " + entityType + " " + entityId + " rev=" + revision
                ));
    }

    private UUID createMedia(UUID uploaderId, String sha256) {
        UUID mediaId = UUID.randomUUID();
        MediaFileEntity media = new MediaFileEntity(
                mediaId,
                uploaderId,
                mediaId + ".jpg",
                "image/jpeg",
                1024L,
                sha256,
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        mediaFileRepository.saveAndFlush(media);
        return mediaId;
    }

    private UUID createActiveGroupWithOwner(String name, UUID ownerId) {
        UUID groupId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        GroupEntity group = new GroupEntity(groupId, name, "Mô tả nhóm " + name, null, GroupPrivacy.PUBLIC.name(), ownerId, now);
        group.setStatus(GroupStatus.ACTIVE.name());
        groupRepository.saveAndFlush(group);
        groupMemberRepository.saveAndFlush(new GroupMemberEntity(
                groupId, ownerId, GroupRoleCode.OWNER.name(), GroupMemberStatus.APPROVED.name(), now
        ));
        return groupId;
    }

    private void insertAcceptedFriendship(UUID userA, UUID userB) {
        UUID low = userA.toString().compareTo(userB.toString()) < 0 ? userA : userB;
        UUID high = userA.toString().compareTo(userB.toString()) < 0 ? userB : userA;
        jdbcTemplate.update(
                "INSERT INTO friendships (user_low_id, user_high_id, requester_id, status, created_at, updated_at) VALUES (?, ?, ?, 'ACCEPTED', NOW(), NOW())",
                low, high, userA
        );
    }

    private UUID createDirectConversation(UUID participantId) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", participantId.toString()
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private UUID createGroupConversation(String name, List<UUID> participantIds) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", name,
                                "participantIds", participantIds.stream().map(UUID::toString).toList()
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return UUID.fromString(objectMapper.readTree(res.getResponse().getContentAsString()).get("id").asText());
    }

    private String loginAndGetToken(String username, String password) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "usernameOrEmail", username,
                                "password", password
                        ))))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private int countRows(String tableName) {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + tableName, Integer.class);
        return count == null ? 0 : count;
    }

    private String bearer(String token) {
        return "Bearer " + token;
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
