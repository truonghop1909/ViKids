package com.vikids.social.moderation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.chat.entity.ConversationEntity;
import com.vikids.social.chat.entity.ConversationParticipantEntity;
import com.vikids.social.chat.entity.DirectMessageEntity;
import com.vikids.social.chat.repository.ConversationParticipantRepository;
import com.vikids.social.chat.repository.ConversationRepository;
import com.vikids.social.chat.repository.DirectMessageRepository;
import com.vikids.social.comment.entity.CommentEntity;
import com.vikids.social.comment.repository.CommentRepository;
import com.vikids.social.common.enums.ConversationRoleCode;
import com.vikids.social.common.enums.ConversationType;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.group.repository.GroupRepository;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.service.MediaStorageService;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.ModerationDtos.AiSourceScoresDto;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.policy.PolicyConfig;
import com.vikids.social.moderation.policy.PriorityScoreRefreshJob;
import com.vikids.social.moderation.policy.PriorityScoreService;
import com.vikids.social.moderation.policy.SpamStrikeAndAggregationService;
import com.vikids.social.moderation.repository.AiAnalysisRepository;
import com.vikids.social.moderation.service.ModerationJobEnqueueService;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationRealtimeSink;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationUpdatedEvent;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationUpdatedSsePayload;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedEvent;
import com.vikids.social.moderation.worker.AiModerationClient;
import com.vikids.social.moderation.worker.ModerationJobProcessor;
import com.vikids.social.moderation.worker.ModerationWorker;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.post.PostCacheService.PublicPostSnapshot;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
@Import(PolicyAndPriorityIntegrationTest.RecordingRealtimeSinkConfig.class)
class PolicyAndPriorityIntegrationTest {

    static class RecordingRealtimeSink implements ModerationRealtimeSink {
        private final List<ModerationUpdatedEvent> moderationEvents = new CopyOnWriteArrayList<>();
        private final List<QueueItemUpdatedEvent> queueEvents = new CopyOnWriteArrayList<>();

        @Override
        public void onModerationUpdated(ModerationUpdatedEvent event) {
            moderationEvents.add(event);
        }

        @Override
        public void onQueueItemUpdated(QueueItemUpdatedEvent event) {
            queueEvents.add(event);
        }

        List<ModerationUpdatedEvent> moderationEvents() {
            return List.copyOf(moderationEvents);
        }

        List<QueueItemUpdatedEvent> queueEvents() {
            return List.copyOf(queueEvents);
        }

        void clear() {
            moderationEvents.clear();
            queueEvents.clear();
        }
    }

    @TestConfiguration
    static class RecordingRealtimeSinkConfig {
        @Bean
        RecordingRealtimeSink recordingRealtimeSink() {
            return new RecordingRealtimeSink();
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ModerationWorker moderationWorker;

    @Autowired
    private ModerationJobProcessor moderationJobProcessor;

    @Autowired
    private ModerationJobEnqueueService enqueueService;

    @Autowired
    private PriorityScoreService priorityScoreService;

    @Autowired
    private PriorityScoreRefreshJob priorityScoreRefreshJob;

    @Autowired
    private SpamStrikeAndAggregationService spamService;

    @Autowired
    private AiAnalysisRepository aiAnalysisRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private PostCacheService postCacheService;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ConversationParticipantRepository participantRepository;

    @Autowired
    private DirectMessageRepository directMessageRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private MediaStorageService mediaStorageService;

    @Autowired
    private GroupRepository groupRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private DevDataSeeder devDataSeeder;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private RecordingRealtimeSink realtimeSink;

    @MockitoBean
    private AiModerationClient aiModerationClient;

    private UUID user1Id;
    private UUID user2Id;
    private String user1Token;
    private String user2Token;
    private final List<String> createdStoragePaths = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        Mockito.reset(aiModerationClient);
        moderationWorker.resetCircuitBreaker();
        realtimeSink.clear();
        clearAllCaches();
        cleanupDatabase();
        devDataSeeder.seedDefaultAccounts();

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();
        // Đặt tuổi tài khoản user1/user2 > 24h mặc định để test các luồng nghiệp vụ chuẩn
        OffsetDateTime aged = OffsetDateTime.now(ZoneOffset.UTC).minusDays(5);
        jdbcTemplate.update("UPDATE users SET created_at = ? WHERE id IN (?, ?)", aged, user1Id, user2Id);

        user1Token = loginAndGetToken("user1", "User1234!");
        user2Token = loginAndGetToken("user2", "User1234!");
    }

    @AfterEach
    void tearDown() {
        moderationWorker.resetCircuitBreaker();
        realtimeSink.clear();
        clearAllCaches();
        cleanupDatabase();
        for (String path : createdStoragePaths) {
            mediaStorageService.deleteIfExists(path);
        }
        createdStoragePaths.clear();
    }

    // =========================================================================
    // 1. End-to-end Worker + PolicyEngine v1.0 cho POST văn bản (4 mức chính)
    // =========================================================================

    @Test
    void postPureText_policyEngineAppliesLowReviewHighCritical_andRecordsAiAnalysisAndAuditLogs() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        PostEntity lowPost = createPost(user1Id, "Bài viết trong sáng", now);
        PostEntity reviewPost = createPost(user1Id, "Bài viết mỉa mai vùng xám", now.plusSeconds(1));
        PostEntity highPost = createPost(user1Id, "Bài viết xúc phạm mức HIGH", now.plusSeconds(2));
        PostEntity criticalPost = createPost(user1Id, "Bài viết cực đoan mức CRITICAL", now.plusSeconds(3));

        ModerationJobEntity lowJob = enqueuePostJob(lowPost, now);
        ModerationJobEntity reviewJob = enqueuePostJob(reviewPost, now.plusSeconds(1));
        ModerationJobEntity highJob = enqueuePostJob(highPost, now.plusSeconds(2));
        ModerationJobEntity criticalJob = enqueuePostJob(criticalPost, now.plusSeconds(3));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload p = inv.getArgument(0);
                    if (p.contentId().equals(lowPost.getId().toString())) {
                        return textAdvisory(p, 0.12, "CLEAN", "ALLOW", false, List.of());
                    }
                    if (p.contentId().equals(reviewPost.getId().toString())) {
                        return textAdvisory(p, 0.50, "TOXIC", "NEEDS_REVIEW", false, List.of("sarcasm_suspected"));
                    }
                    if (p.contentId().equals(highPost.getId().toString())) {
                        return textAdvisory(p, 0.80, "TOXIC", "FLAG", false, List.of("directed_insult_candidate"));
                    }
                    return textAdvisory(p, 0.95, "TOXIC", "HOLD", false, List.of("lexicon_hit_severe"));
                });

        assertThat(moderationWorker.pollOnceAndAwait(now.plusSeconds(4))).isEqualTo(4);

        PostEntity reloadedLow = postRepository.findById(lowPost.getId()).orElseThrow();
        assertThat(reloadedLow.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloadedLow.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
        assertThat(reloadedLow.getRiskTier()).isEqualTo(RiskTier.LOW.name());
        assertThat(reloadedLow.getPolicyVersion()).isEqualTo(PolicyConfig.DEFAULT_POLICY_VERSION);
        assertThat(reloadedLow.getPriorityScore()).isZero();

        PostEntity reloadedReview = postRepository.findById(reviewPost.getId()).orElseThrow();
        assertThat(reloadedReview.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloadedReview.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(reloadedReview.getRiskTier()).isEqualTo(RiskTier.REVIEW.name());
        assertThat(reloadedReview.getPriorityScore()).isCloseTo(25.0, within(0.1));

        PostEntity reloadedHigh = postRepository.findById(highPost.getId()).orElseThrow();
        assertThat(reloadedHigh.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED_FLAGGED.name());
        assertThat(reloadedHigh.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(reloadedHigh.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedHigh.getPriorityScore()).isCloseTo(60.0, within(0.1));

        PostEntity reloadedCritical = postRepository.findById(criticalPost.getId()).orElseThrow();
        assertThat(reloadedCritical.getVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW.name());
        assertThat(reloadedCritical.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(reloadedCritical.getRiskTier()).isEqualTo(RiskTier.CRITICAL.name());
        assertThat(reloadedCritical.getPriorityScore()).isCloseTo(75.0, within(0.1));

        // Xác nhận ai_analyses & audit_logs (policy_version = v1.0) được ghi đầy đủ
        assertThat(aiAnalysisRepository.findByJobId(lowJob.getId())).isPresent();
        assertThat(aiAnalysisRepository.findByJobId(reviewJob.getId())).isPresent();
        assertThat(aiAnalysisRepository.findByJobId(highJob.getId())).isPresent();
        assertThat(aiAnalysisRepository.findByJobId(criticalJob.getId())).isPresent();

        Map<String, Object> criticalAudit = jdbcTemplate.queryForMap(
                """
                SELECT actor_role, event_type, before_visibility, after_visibility, policy_version, reason
                FROM audit_logs
                WHERE entity_type = 'POST' AND entity_id = ? AND event_type = 'AI_POLICY_APPLIED'
                """,
                criticalPost.getId()
        );
        assertThat(criticalAudit.get("actor_role")).isEqualTo("SYSTEM");
        assertThat(criticalAudit.get("before_visibility")).isEqualTo("PUBLISHED");
        assertThat(criticalAudit.get("after_visibility")).isEqualTo("HELD_FOR_REVIEW");
        assertThat(criticalAudit.get("policy_version")).isEqualTo("v1.0");
        assertThat((String) criticalAudit.get("reason")).isNotBlank();

        // Chờ listener @Async AFTER_COMMIT nhận đủ sự kiện moderation.updated & queue.item_updated
        awaitRealtimeEventCount(2, 3);
        assertThat(realtimeSink.moderationEvents())
                .extracting(e -> e.payload().entityId())
                .contains(highPost.getId(), criticalPost.getId());
        // Xác nhận payload SSE moderation.updated tuân thủ đúng 8 trường docs/04 Mục 8 (tuyệt đối không lộ priorityScore cho USER)
        ModerationUpdatedSsePayload sampleModerationPayload = realtimeSink.moderationEvents().getFirst().payload();
        JsonNode serializedModerationPayload = objectMapper.valueToTree(sampleModerationPayload);
        assertThat(serializedModerationPayload.has("priorityScore")).isFalse();
        assertThat(serializedModerationPayload.size()).isEqualTo(8);
        assertThat(serializedModerationPayload.has("entityType")).isTrue();
        assertThat(serializedModerationPayload.has("entityId")).isTrue();
        assertThat(serializedModerationPayload.has("conversationId")).isTrue();
        assertThat(serializedModerationPayload.has("contentRevision")).isTrue();
        assertThat(serializedModerationPayload.has("visibilityStatus")).isTrue();
        assertThat(serializedModerationPayload.has("reviewStatus")).isTrue();
        assertThat(serializedModerationPayload.has("riskTier")).isTrue();
        assertThat(serializedModerationPayload.has("updatedAt")).isTrue();

        assertThat(realtimeSink.queueEvents())
                .extracting(e -> e.payload().entityId())
                .contains(reviewPost.getId(), highPost.getId(), criticalPost.getId());
    }

    // =========================================================================
    // 2. POST có ảnh: HIGH (Visual Safety 0.78 / OCR 0.80) -> HELD_FOR_REVIEW + khóa media + evict cache;
    //    CRITICAL (Visual Safety 0.91) -> HIDDEN + NOT_REQUIRED
    // =========================================================================

    @Test
    void postWithMedia_highVisualAndOcrHeldForReviewLocksMediaAndEvictsCache_criticalVisualAutoHides() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        PostEntity visualHighPost = createPost(user1Id, "Ảnh vùng nhạy cảm mức HIGH", now);
        MediaFileEntity visualHighMedia = createStoredMediaAttachedToPost(user1Id, visualHighPost.getId(), "sha-post-vis-high", now);

        PostEntity ocrHighPost = createPost(user1Id, "Ảnh meme chứa chữ xấu mức HIGH", now.plusSeconds(1));
        MediaFileEntity ocrHighMedia = createStoredMediaAttachedToPost(user1Id, ocrHighPost.getId(), "sha-post-ocr-high", now.plusSeconds(1));

        PostEntity visualCriticalPost = createPost(user1Id, "Ảnh vi phạm mức CRITICAL", now.plusSeconds(2));
        MediaFileEntity visualCriticalMedia = createStoredMediaAttachedToPost(user1Id, visualCriticalPost.getId(), "sha-post-vis-crit", now.plusSeconds(2));

        // Làm nóng CACHE_POST_DETAILS trước khi Worker chạy và xác nhận media đang tải 200 OK
        PublicPostSnapshot warmed = postCacheService.getPostSnapshot(visualHighPost.getId());
        assertThat(warmed).isNotNull();
        assertThat(warmed.visibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());

        mockMvc.perform(get("/api/v1/media/{id}", visualHighMedia.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk());

        enqueuePostJob(visualHighPost, now);
        enqueuePostJob(ocrHighPost, now.plusSeconds(1));
        enqueuePostJob(visualCriticalPost, now.plusSeconds(2));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload p = inv.getArgument(0);
                    boolean multimodal = inv.getArgument(1);
                    assertThat(multimodal).isTrue();
                    if (p.contentId().equals(visualHighPost.getId().toString())) {
                        return multimodalAdvisory(p, 0.78, "NSFW", "HOLD", 0.05, 0.05, 0.78, 0.02, List.of("nsfw_detected"));
                    }
                    if (p.contentId().equals(ocrHighPost.getId().toString())) {
                        return multimodalAdvisory(p, 0.80, "TOXIC", "HOLD", 0.05, 0.80, 0.02, 0.02, List.of("ocr_toxic_detected"));
                    }
                    return multimodalAdvisory(p, 0.91, "NSFW", "HIDE", 0.05, 0.05, 0.91, 0.05, List.of("nsfw_detected"));
                });

        assertThat(moderationWorker.pollOnceAndAwait(now.plusSeconds(3))).isEqualTo(3);

        // 2a. visual_nsfw = 0.78 -> HELD_FOR_REVIEW + QUEUED (W_tier = 60), evict cache, khóa tải media 403/404
        PostEntity reloadedVisHigh = postRepository.findById(visualHighPost.getId()).orElseThrow();
        assertThat(reloadedVisHigh.getVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW.name());
        assertThat(reloadedVisHigh.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(reloadedVisHigh.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedVisHigh.getPriorityScore()).isCloseTo(60.0, within(0.1));

        PublicPostSnapshot afterEvict = postCacheService.getPostSnapshot(visualHighPost.getId());
        assertThat(afterEvict).isNotNull();
        assertThat(afterEvict.visibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW.name());

        mockMvc.perform(get("/api/v1/media/{id}", visualHighMedia.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{id}", visualHighMedia.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());
        mockMvc.perform(get("/api/v1/media/{id}", visualHighMedia.getId()))
                .andExpect(status().isNotFound());

        // 2b. ocr = 0.80 -> HELD_FOR_REVIEW + QUEUED (W_tier = 60), khóa media 403/404
        PostEntity reloadedOcrHigh = postRepository.findById(ocrHighPost.getId()).orElseThrow();
        assertThat(reloadedOcrHigh.getVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW.name());
        assertThat(reloadedOcrHigh.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(reloadedOcrHigh.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
        assertThat(reloadedOcrHigh.getPriorityScore()).isCloseTo(60.0, within(0.1));

        mockMvc.perform(get("/api/v1/media/{id}", ocrHighMedia.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden());

        // 2c. visual_nsfw = 0.91 -> HIDDEN + NOT_REQUIRED (tự xóa mềm, không đẩy hàng chờ Mod)
        PostEntity reloadedCrit = postRepository.findById(visualCriticalPost.getId()).orElseThrow();
        assertThat(reloadedCrit.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedCrit.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
        assertThat(reloadedCrit.getRiskTier()).isEqualTo(RiskTier.CRITICAL.name());
        assertThat(reloadedCrit.getPriorityScore()).isZero();

        mockMvc.perform(get("/api/v1/media/{id}", visualCriticalMedia.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/media/{id}", visualCriticalMedia.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isNotFound());
    }

    // =========================================================================
    // 3. DIRECT_MESSAGE có ảnh: RULE-S07 (LOW/REVIEW/UNKNOWN -> NOT_REQUIRED,
    //    HIGH visual/OCR -> HELD_FOR_REVIEW + QUEUED, CRITICAL -> HIDDEN + NOT_REQUIRED)
    // =========================================================================

    @Test
    void directMessageWithMedia_enforcesRuleS07AcrossLowReviewUnknownHighAndCritical() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        ConversationEntity conv = createDirectConversation(user1Id, user2Id, now);

        DirectMessageEntity lowDm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-dm-low", now);
        DirectMessageEntity reviewDm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-dm-review", now.plusSeconds(1));
        DirectMessageEntity unknownDm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-dm-unknown", now.plusSeconds(2));
        DirectMessageEntity highVisDm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-dm-high-vis", now.plusSeconds(3));
        DirectMessageEntity highOcrDm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-dm-high-ocr", now.plusSeconds(4));
        DirectMessageEntity critVisDm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-dm-crit-vis", now.plusSeconds(5));
        DirectMessageEntity critOcrDm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-dm-crit-ocr", now.plusSeconds(6));

        enqueueDirectMessageJob(lowDm, now);
        enqueueDirectMessageJob(reviewDm, now.plusSeconds(1));
        enqueueDirectMessageJob(unknownDm, now.plusSeconds(2));
        enqueueDirectMessageJob(highVisDm, now.plusSeconds(3));
        enqueueDirectMessageJob(highOcrDm, now.plusSeconds(4));
        enqueueDirectMessageJob(critVisDm, now.plusSeconds(5));
        enqueueDirectMessageJob(critOcrDm, now.plusSeconds(6));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload p = inv.getArgument(0);
                    String id = p.contentId();
                    if (id.equals(lowDm.getId().toString())) {
                        return multimodalAdvisory(p, 0.10, "CLEAN", "ALLOW", 0.05, 0.05, 0.05, 0.05, List.of());
                    }
                    if (id.equals(reviewDm.getId().toString())) {
                        return multimodalAdvisory(p, 0.50, "NSFW", "NEEDS_REVIEW", 0.05, 0.05, 0.50, 0.05, List.of("visual_safety_borderline"));
                    }
                    if (id.equals(unknownDm.getId().toString())) {
                        return multimodalAdvisory(p, 0.0, "UNKNOWN", "NEEDS_REVIEW", null, null, null, null, List.of());
                    }
                    if (id.equals(highVisDm.getId().toString())) {
                        return multimodalAdvisory(p, 0.75, "VIOLENCE", "HOLD", 0.05, 0.05, 0.05, 0.75, List.of("violence_detected"));
                    }
                    if (id.equals(highOcrDm.getId().toString())) {
                        return multimodalAdvisory(p, 0.82, "TOXIC", "HOLD", 0.05, 0.82, 0.05, 0.05, List.of("ocr_toxic_detected"));
                    }
                    if (id.equals(critVisDm.getId().toString())) {
                        return multimodalAdvisory(p, 0.90, "NSFW", "HIDE", 0.05, 0.05, 0.90, 0.05, List.of("nsfw_detected"));
                    }
                    return multimodalAdvisory(p, 0.93, "TOXIC", "HIDE", 0.05, 0.93, 0.05, 0.05, List.of("ocr_toxic_detected"));
                });

        // Batch size mặc định là 5 -> chạy 2 đợt để xử lý hết 7 job
        int totalProcessed = moderationWorker.pollOnceAndAwait(now.plusSeconds(7))
                + moderationWorker.pollOnceAndAwait(now.plusSeconds(8));
        assertThat(totalProcessed).isEqualTo(7);

        // LOW / REVIEW / UNKNOWN tự quét -> PUBLISHED + NOT_REQUIRED (Zero-Human-Eyes)
        for (UUID id : List.of(lowDm.getId(), reviewDm.getId(), unknownDm.getId())) {
            DirectMessageEntity dm = directMessageRepository.findById(id).orElseThrow();
            assertThat(dm.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
            assertThat(dm.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
            assertThat(dm.getPriorityScore()).isZero();
            assertThat(dm.getPolicyVersion()).isEqualTo("v1.0");
        }

        // HIGH visual (0.75) & HIGH ocr (0.82) -> HELD_FOR_REVIEW + QUEUED (W_tier = 60, view_count = 0) + khóa media
        for (DirectMessageEntity dmExpected : List.of(highVisDm, highOcrDm)) {
            DirectMessageEntity dm = directMessageRepository.findById(dmExpected.getId()).orElseThrow();
            assertThat(dm.getVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW.name());
            assertThat(dm.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
            assertThat(dm.getRiskTier()).isEqualTo(RiskTier.HIGH.name());
            assertThat(dm.getPriorityScore()).isCloseTo(60.0, within(0.1));

            mockMvc.perform(get("/api/v1/media/{id}", dm.getMediaId())
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/v1/media/{id}", dm.getMediaId())
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                    .andExpect(status().isForbidden());
        }

        // CRITICAL visual (0.90) & CRITICAL ocr (0.93) -> HIDDEN + NOT_REQUIRED
        for (DirectMessageEntity dmExpected : List.of(critVisDm, critOcrDm)) {
            DirectMessageEntity dm = directMessageRepository.findById(dmExpected.getId()).orElseThrow();
            assertThat(dm.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
            assertThat(dm.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
            assertThat(dm.getRiskTier()).isEqualTo(RiskTier.CRITICAL.name());
            assertThat(dm.getPriorityScore()).isZero();
        }
    }

    // =========================================================================
    // 4. PriorityScoreService (đủ 5 thực thể, Lớp 5 lọc & trần 100), /posts/{id}/view & RefreshJob
    // =========================================================================

    @Test
    void priorityScore_allFiveEntities_layer5FiltersAndReportCap100_viewHookAndRefreshJob() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // 4a. Tạo 10 reporter hợp lệ (>24h), 1 reporter nick mới (<24h), 1 reporter bị false_report >= 5
        List<UUID> validReporters = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            validReporters.add(createUser("rep_valid_" + i, now.minusDays(5)));
        }
        UUID youngReporter = createUser("rep_young", now.minusHours(2));
        UUID falseReporter = createUser("rep_false", now.minusDays(10));
        for (int i = 0; i < 5; i++) {
            priorityScoreService.recordFalseReport(falseReporter, now.minusMinutes(15));
        }
        assertThat(priorityScoreService.isFalseReporterPenalized(falseReporter, now)).isTrue();

        // 4b. POST với 10 báo cáo hợp lệ + 2 báo cáo bị loại -> trần cứng 100 điểm từ báo cáo
        PostEntity floodedPost = createPost(user1Id, "Bài bị report flood", now.minusMinutes(50));
        floodedPost.setRiskTier(RiskTier.HIGH.name());
        floodedPost.setReviewStatus(ReviewStatus.QUEUED.name());
        floodedPost.setViewCount(31L); // log2(32) = 5 -> 50.0
        postRepository.save(floodedPost);

        for (UUID repId : validReporters) {
            insertOpenReport(EntityType.POST, floodedPost.getId(), 1, repId, now.minusMinutes(10));
        }
        insertOpenReport(EntityType.POST, floodedPost.getId(), 1, youngReporter, now.minusMinutes(9));
        insertOpenReport(EntityType.POST, floodedPost.getId(), 1, falseReporter, now.minusMinutes(8));

        double floodedScore = priorityScoreService.recalculateForPost(floodedPost, now);
        // W_tier(60) + min(25*10, 100)=100 + 10*log2(32)=50 + min(50*0.2, 20)=10 = 220.0
        assertThat(floodedScore).isCloseTo(220.0, within(0.05));

        // 4c. POST chỉ có 1 hợp lệ + 1 nick mới + 1 false reporter -> chỉ tính đúng 1 báo cáo (25 điểm)
        PostEntity filteredPost = createPost(user1Id, "Bài test lọc Lớp 5", now);
        filteredPost.setRiskTier(RiskTier.REVIEW.name());
        filteredPost.setReviewStatus(ReviewStatus.QUEUED.name());
        postRepository.save(filteredPost);
        insertOpenReport(EntityType.POST, filteredPost.getId(), 1, validReporters.getFirst(), now);
        insertOpenReport(EntityType.POST, filteredPost.getId(), 1, youngReporter, now);
        insertOpenReport(EntityType.POST, filteredPost.getId(), 1, falseReporter, now);

        double filteredScore = priorityScoreService.recalculateForPost(filteredPost, now);
        // W_tier(25) + 25*1 + 0 + 0 = 50.0
        assertThat(filteredScore).isCloseTo(50.0, within(0.05));

        // 4d. COMMENT kế thừa posts.view_count & DIRECT_MESSAGE dùng view_count = 0 + MIN(reports.created_at)
        CommentEntity queuedComment = createComment(floodedPost.getId(), user2Id, "Bình luận kế thừa view", now.minusMinutes(25));
        queuedComment.setRiskTier(RiskTier.REVIEW.name());
        queuedComment.setReviewStatus(ReviewStatus.QUEUED.name());
        commentRepository.save(queuedComment);
        double commentScore = priorityScoreService.recalculateForComment(queuedComment, now);
        // W_tier(25) + 0 + 10*log2(32)=50 + 25*0.2(5) = 80.0
        assertThat(commentScore).isCloseTo(80.0, within(0.05));

        ConversationEntity conv = createDirectConversation(user1Id, user2Id, now.minusDays(20));
        DirectMessageEntity oldDm = new DirectMessageEntity(
                UUID.randomUUID(), conv.getId(), user1Id, null, "Tin cũ bị báo cáo muộn", null, null, now.minusDays(15)
        );
        oldDm.setRiskTier(RiskTier.HIGH.name());
        oldDm.setReviewStatus(ReviewStatus.QUEUED.name());
        directMessageRepository.save(oldDm);
        insertOpenReport(EntityType.DIRECT_MESSAGE, oldDm.getId(), 1, validReporters.get(1), now.minusMinutes(15));
        double dmScore = priorityScoreService.recalculateForDirectMessage(oldDm, now);
        // W_tier(60) + 25*1 + 0 + 15*0.2(3) = 88.0 (không lấy tuổi 15 ngày của dm!)
        assertThat(dmScore).isCloseTo(88.0, within(0.05));

        // 4e. USER & GROUP dùng MIN(open reports.created_at), tuyệt đối không dùng users.created_at / groups.created_at
        UUID oldUserId = createUser("veteran_user", now.minusDays(400));
        UserEntity oldUser = userRepository.findById(oldUserId).orElseThrow();
        oldUser.setReviewStatus(ReviewStatus.QUEUED.name());
        userRepository.save(oldUser);
        insertOpenReport(EntityType.USER, oldUserId, 0, validReporters.get(2), now.minusMinutes(20));
        double userScore = priorityScoreService.recalculateForUser(oldUser, now);
        // W_tier(25) + 25*1 + 0 + 20*0.2(4) = 54.0
        assertThat(userScore).isCloseTo(54.0, within(0.05));

        GroupEntity oldGroup = new GroupEntity(
                UUID.randomUUID(), "Nhóm lâu năm", "Mô tả", null, GroupPrivacy.PUBLIC.name(), user1Id, now.minusDays(300)
        );
        oldGroup.setReviewStatus(ReviewStatus.APPEALED.name());
        groupRepository.save(oldGroup);
        insertOpenReport(EntityType.GROUP, oldGroup.getId(), 0, validReporters.get(3), now.minusMinutes(10));
        double groupScore = priorityScoreService.recalculateForGroup(oldGroup, now);
        // W_tier(70 APPEALED) + 25*1 + 0 + 10*0.2(2) = 97.0
        assertThat(groupScore).isCloseTo(97.0, within(0.05));

        // 4f. POST /api/v1/posts/{id}/view trên bài đang QUEUED -> tăng view_count & tự cập nhật priority_score (cho cả bài & comment con)
        PostEntity viewedPost = createPost(user1Id, "Bài viết đang QUEUED nhận lượt xem", now);
        viewedPost.setRiskTier(RiskTier.REVIEW.name());
        viewedPost.setReviewStatus(ReviewStatus.QUEUED.name());
        viewedPost.setPriorityScore(25.0);
        postRepository.save(viewedPost);

        CommentEntity childQueuedComment = createComment(viewedPost.getId(), user2Id, "Comment con đang QUEUED", now);
        childQueuedComment.setRiskTier(RiskTier.REVIEW.name());
        childQueuedComment.setReviewStatus(ReviewStatus.QUEUED.name());
        childQueuedComment.setPriorityScore(25.0);
        commentRepository.save(childQueuedComment);

        mockMvc.perform(post("/api/v1/posts/{postId}/view", viewedPost.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user2Token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.viewCount").value(1));

        PostEntity afterViewPost = postRepository.findById(viewedPost.getId()).orElseThrow();
        // 10 * log2(1 + 1) = 10.0 -> 25 + 10 = 35.0
        assertThat(afterViewPost.getViewCount()).isEqualTo(1L);
        assertThat(afterViewPost.getPriorityScore()).isGreaterThanOrEqualTo(35.0);

        CommentEntity afterViewComment = commentRepository.findById(childQueuedComment.getId()).orElseThrow();
        assertThat(afterViewComment.getPriorityScore()).isGreaterThanOrEqualTo(35.0);

        // 4g. PriorityScoreRefreshJob chống đóng băng age_minutes cho mục < 100 phút và bỏ qua mục đã quá 100 phút
        PostEntity agingPost = createPost(user1Id, "Bài chờ 40 phút chưa cập nhật", now.minusMinutes(40));
        agingPost.setRiskTier(RiskTier.REVIEW.name());
        agingPost.setReviewStatus(ReviewStatus.QUEUED.name());
        agingPost.setPriorityScore(25.0);
        postRepository.save(agingPost);

        PostEntity saturatedPost = createPost(user1Id, "Bài cũ 200 phút đã qua trần tuổi", now.minusMinutes(200));
        saturatedPost.setRiskTier(RiskTier.REVIEW.name());
        saturatedPost.setReviewStatus(ReviewStatus.QUEUED.name());
        saturatedPost.setPriorityScore(45.0);
        postRepository.save(saturatedPost);

        int refreshed = priorityScoreRefreshJob.refreshAgingScores(now);
        assertThat(refreshed).isGreaterThanOrEqualTo(1);

        PostEntity afterRefreshAging = postRepository.findById(agingPost.getId()).orElseThrow();
        // W_tier(25) + 40*0.2(8) = 33.0
        assertThat(afterRefreshAging.getPriorityScore()).isCloseTo(33.0, within(0.1));

        PostEntity afterRefreshSaturated = postRepository.findById(saturatedPost.getId()).orElseThrow();
        assertThat(afterRefreshSaturated.getPriorityScore()).isCloseTo(45.0, within(0.001));
    }

    // =========================================================================
    // 5. Chống spam Lớp 3 (Strike Cooldown: 3/30p -> 15p; 5/24h -> 2h + QUEUED USER)
    // =========================================================================

    @Test
    void layer3StrikeCooldown_3StrikesBlocksWrite429AllowsFeed_5StrikesEscalatesUserToQueue() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // 3 bài vi phạm HIGH trong 30 phút qua ModerationWorker -> kích hoạt cooldown 15 phút
        for (int i = 0; i < 3; i++) {
            PostEntity p = createPost(user1Id, "Bài vi phạm strike #" + i, now.minusMinutes(20 - i * 5L));
            enqueuePostJob(p, now.minusMinutes(20 - i * 5L));
        }

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    return textAdvisory(payload, 0.82, "TOXIC", "FLAG", false, List.of());
                });

        assertThat(moderationWorker.pollOnceAndAwait(now)).isEqualTo(3);

        // POST /api/v1/posts bị RateLimitFilter chặn 429 + Retry-After (15 phút)
        MvcResult blockedWrite = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Thử đăng bài khi đang cooldown\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andReturn();
        long retryAfter15m = Long.parseLong(blockedWrite.getResponse().getHeader(HttpHeaders.RETRY_AFTER));
        assertThat(retryAfter15m).isBetween(1L, 900L);

        // Đọc Feed vẫn hoạt động bình thường (200 OK)
        mockMvc.perform(get("/api/v1/feed")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token))
                .andExpect(status().isOk());

        // Chưa chạm 5 strike -> users.review_status vẫn là NOT_REQUIRED
        UserEntity userAfter3 = userRepository.findById(user1Id).orElseThrow();
        assertThat(userAfter3.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());

        // Thêm 2 vi phạm nữa trong vòng 24h (tổng 5 strike) -> nâng cooldown 2 giờ + đẩy users.review_status = QUEUED
        for (int i = 3; i < 5; i++) {
            PostEntity p = createPost(user1Id, "Bài vi phạm strike #" + i, now.plusSeconds(i));
            enqueuePostJob(p, now.plusSeconds(i));
        }
        assertThat(moderationWorker.pollOnceAndAwait(now.plusSeconds(10))).isEqualTo(2);

        MvcResult blockedLong = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + user1Token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"body\":\"Thử đăng bài sau 5 strike\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andReturn();
        long retryAfter2h = Long.parseLong(blockedLong.getResponse().getHeader(HttpHeaders.RETRY_AFTER));
        assertThat(retryAfter2h).isGreaterThan(3600L);

        UserEntity userAfter5 = userRepository.findById(user1Id).orElseThrow();
        assertThat(userAfter5.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(userAfter5.getPriorityScore()).isGreaterThanOrEqualTo(25.0);

        Integer strikeAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'USER' AND entity_id = ? AND event_type = ?",
                Integer.class,
                user1Id,
                SpamStrikeAndAggregationService.EVENT_USER_ESCALATED_STRIKE
        );
        assertThat(strikeAuditCount).isGreaterThanOrEqualTo(1);

        // Xác nhận sự kiện queue.item_updated được phát cho thực thể USER leo thang Lớp 3 (riskTier = null)
        awaitQueueEventForEntity(EntityType.USER, user1Id);
        assertThat(realtimeSink.queueEvents())
                .anySatisfy(e -> {
                    assertThat(e.payload().entityType()).isEqualTo(EntityType.USER.name());
                    assertThat(e.payload().entityId()).isEqualTo(user1Id);
                    assertThat(e.payload().reviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
                    assertThat(e.payload().riskTier()).isNull();
                    assertThat(e.payload().priorityScore()).isGreaterThanOrEqualTo(25.0);
                });
    }

    // =========================================================================
    // 6. Chống spam Lớp 4 (Gom ca >= 5 mục QUEUED cùng lúc về USER)
    // =========================================================================

    @Test
    void layer4SpamAggregation_fiveQueuedItemsAcrossPostsAndComments_escalatesUserAndLogsAudit() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        // Dùng mức REVIEW (0.50) để không kích strike Lớp 3, chứng minh độc lập Lớp 4 gom >= 5 mục QUEUED
        PostEntity p1 = createPost(user2Id, "Spam review #1", now);
        PostEntity p2 = createPost(user2Id, "Spam review #2", now.plusSeconds(1));
        PostEntity p3 = createPost(user2Id, "Spam review #3", now.plusSeconds(2));
        CommentEntity c1 = createComment(p1.getId(), user2Id, "Comment review #4", now.plusSeconds(3));
        CommentEntity c2 = createComment(p1.getId(), user2Id, "Comment review #5", now.plusSeconds(4));

        enqueuePostJob(p1, now);
        enqueuePostJob(p2, now.plusSeconds(1));
        enqueuePostJob(p3, now.plusSeconds(2));
        enqueueCommentJob(c1, now.plusSeconds(3));
        enqueueCommentJob(c2, now.plusSeconds(4));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    return textAdvisory(payload, 0.50, "TOXIC", "NEEDS_REVIEW", false, List.of("context_conflict"));
                });

        // Worker pool có maxPoolSize = 4 slot song song -> chạy 2 đợt poll để xử lý trọn vẹn cả 5 job
        int totalProcessed = moderationWorker.pollOnceAndAwait(now.plusSeconds(5))
                + moderationWorker.pollOnceAndAwait(now.plusSeconds(6));
        assertThat(totalProcessed).isEqualTo(5);

        UserEntity escalatedUser = userRepository.findById(user2Id).orElseThrow();
        assertThat(escalatedUser.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(escalatedUser.getPriorityScore()).isGreaterThanOrEqualTo(30.0);

        Integer aggAuditCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM audit_logs WHERE entity_type = 'USER' AND entity_id = ? AND event_type = ?",
                Integer.class,
                user2Id,
                SpamStrikeAndAggregationService.EVENT_USER_ESCALATED_SPAM_QUEUE
        );
        assertThat(aggAuditCount).isGreaterThanOrEqualTo(1);

        // Xác nhận sự kiện queue.item_updated được phát cho thực thể USER leo thang Lớp 4 (riskTier = null)
        awaitQueueEventForEntity(EntityType.USER, user2Id);
        assertThat(realtimeSink.queueEvents())
                .anySatisfy(e -> {
                    assertThat(e.payload().entityType()).isEqualTo(EntityType.USER.name());
                    assertThat(e.payload().entityId()).isEqualTo(user2Id);
                    assertThat(e.payload().reviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());
                    assertThat(e.payload().riskTier()).isNull();
                    assertThat(e.payload().priorityScore()).isGreaterThanOrEqualTo(30.0);
                });
    }

    // =========================================================================
    // 7. COMMENT CRITICAL -> HELD_FOR_REVIEW evict CACHE_POST_DETAILS bài cha (commentCount giảm đúng)
    // =========================================================================

    @Test
    void commentCriticalHeldForReview_evictsParentPostDetailsCacheAndUpdatesCommentCount() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết có 2 bình luận", now);
        createComment(post.getId(), user2Id, "Bình luận bình thường", now.plusSeconds(1));
        CommentEntity toxicComment = createComment(post.getId(), user2Id, "Bình luận độc hại cực đoan", now.plusSeconds(2));

        // Làm nóng CACHE_POST_DETAILS trước khi Worker chạy
        PublicPostSnapshot beforeSnapshot = postCacheService.getPostSnapshot(post.getId());
        assertThat(beforeSnapshot).isNotNull();
        assertThat(beforeSnapshot.commentCount()).isEqualTo(2L);

        enqueueCommentJob(toxicComment, now.plusSeconds(2));
        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> textAdvisory(inv.getArgument(0), 0.95, "TOXIC", "HOLD", false, List.of("lexicon_hit_severe")));

        assertThat(moderationWorker.pollOnceAndAwait(now.plusSeconds(3))).isEqualTo(1);

        CommentEntity reloadedComment = commentRepository.findById(toxicComment.getId()).orElseThrow();
        assertThat(reloadedComment.getVisibilityStatus()).isEqualTo(VisibilityStatus.HELD_FOR_REVIEW.name());
        assertThat(reloadedComment.getReviewStatus()).isEqualTo(ReviewStatus.QUEUED.name());

        PublicPostSnapshot afterSnapshot = postCacheService.getPostSnapshot(post.getId());
        assertThat(afterSnapshot).isNotNull();
        assertThat(afterSnapshot.commentCount()).isEqualTo(1L);
    }

    // =========================================================================
    // 8. Ảnh CRITICAL tự ẩn HIDDEN + NOT_REQUIRED trên POST & DM: tự xóa claims & đóng OPEN reports
    // =========================================================================

    @Test
    void criticalImageAutoHide_onPostAndDirectMessage_deletesClaimsAndResolvesOpenReports() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        UUID mod1Id = userRepository.findByUsernameIgnoreCase("mod1").orElseThrow().getId();

        PostEntity post = createPost(user1Id, "Bài có ảnh NSFW mức CRITICAL", now);
        createStoredMediaAttachedToPost(user1Id, post.getId(), "sha-crit-cleanup-post", now);
        post.setReviewStatus(ReviewStatus.UNDER_REVIEW.name());
        postRepository.save(post);
        insertOpenReport(EntityType.POST, post.getId(), 1, user2Id, now.minusMinutes(2));
        insertModerationClaim(EntityType.POST, post.getId(), 1, mod1Id, ReviewStatus.QUEUED.name(), now.plusMinutes(10));

        ConversationEntity conv = createDirectConversation(user1Id, user2Id, now);
        DirectMessageEntity dm = createDirectMessageWithMedia(conv.getId(), user1Id, "sha-crit-cleanup-dm", now.plusSeconds(1));
        dm.setReviewStatus(ReviewStatus.UNDER_REVIEW.name());
        directMessageRepository.save(dm);
        insertOpenReport(EntityType.DIRECT_MESSAGE, dm.getId(), 1, user2Id, now.minusMinutes(1));
        insertModerationClaim(EntityType.DIRECT_MESSAGE, dm.getId(), 1, mod1Id, ReviewStatus.QUEUED.name(), now.plusMinutes(10));

        enqueuePostJob(post, now);
        enqueueDirectMessageJob(dm, now.plusSeconds(1));

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> multimodalAdvisory(
                        inv.getArgument(0), 0.92, "NSFW", "HIDE", 0.05, 0.05, 0.92, 0.05, List.of("nsfw_detected")
                ));

        assertThat(moderationWorker.pollOnceAndAwait(now.plusSeconds(2))).isEqualTo(2);

        PostEntity reloadedPost = postRepository.findById(post.getId()).orElseThrow();
        assertThat(reloadedPost.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedPost.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
        assertThat(reloadedPost.getPriorityScore()).isZero();

        DirectMessageEntity reloadedDm = directMessageRepository.findById(dm.getId()).orElseThrow();
        assertThat(reloadedDm.getVisibilityStatus()).isEqualTo(VisibilityStatus.HIDDEN.name());
        assertThat(reloadedDm.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());
        assertThat(reloadedDm.getPriorityScore()).isZero();

        assertThat(countModerationClaims(EntityType.POST, post.getId())).isZero();
        assertThat(countModerationClaims(EntityType.DIRECT_MESSAGE, dm.getId())).isZero();
        assertThat(countReportsByStatus(EntityType.POST, post.getId(), "OPEN")).isZero();
        assertThat(countReportsByStatus(EntityType.POST, post.getId(), "RESOLVED")).isEqualTo(1);
        assertThat(countReportsByStatus(EntityType.DIRECT_MESSAGE, dm.getId(), "OPEN")).isZero();
        assertThat(countReportsByStatus(EntityType.DIRECT_MESSAGE, dm.getId(), "RESOLVED")).isEqualTo(1);
    }

    // =========================================================================
    // 9. PriorityScoreRefreshJob đủ 5 thực thể: vượt mốc 100p chạm trần 20.0, bảo vệ RESOLVED,
    //    bảo toàn boost Lớp 4 của USER có report OPEN, bỏ qua USER/GROUP không có report OPEN
    // =========================================================================

    @Test
    void priorityScoreRefreshJob_allFiveEntities_hitsAgeCapAfter100m_protectsResolvedAndLayer4Boost_skipsNoOpenReport() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        UUID reporterId = createUser("refresh_reporter", now.minusDays(5));

        // 1. POST vừa vượt mốc 100 phút (102p, lần trước dừng ở 97p -> 44.4) phải chạm đúng trần 45.0 (25 + 20)
        PostEntity postCrossing100m = createPost(user1Id, "Post vượt mốc 100p", now.minusMinutes(102));
        postCrossing100m.setRiskTier(RiskTier.REVIEW.name());
        postCrossing100m.setReviewStatus(ReviewStatus.QUEUED.name());
        postCrossing100m.setPriorityScore(44.4);
        postRepository.save(postCrossing100m);

        // 2. POST đã RESOLVED không được ghi đè priority_score
        PostEntity resolvedPost = createPost(user1Id, "Post đã RESOLVED", now.minusMinutes(20));
        resolvedPost.setRiskTier(RiskTier.HIGH.name());
        resolvedPost.setReviewStatus(ReviewStatus.RESOLVED.name());
        resolvedPost.setPriorityScore(0.0);
        postRepository.save(resolvedPost);

        // 3. COMMENT vừa vượt mốc 100p (103p) kế thừa view_count = 7 (10*log2(8) = 30.0) -> chạm đúng trần 75.0 (25 + 30 + 20)
        PostEntity parentWithViews = createPost(user1Id, "Post cha có 7 view", now.minusMinutes(120));
        parentWithViews.setViewCount(7L);
        postRepository.save(parentWithViews);
        CommentEntity commentCrossing100m = createComment(parentWithViews.getId(), user2Id, "Comment vượt 100p", now.minusMinutes(103));
        commentCrossing100m.setRiskTier(RiskTier.REVIEW.name());
        commentCrossing100m.setReviewStatus(ReviewStatus.QUEUED.name());
        commentCrossing100m.setPriorityScore(74.4);
        commentRepository.save(commentCrossing100m);

        // 4. DIRECT_MESSAGE (Gate 1 ảnh HIGH không có report OPEN) vượt mốc 100p (104p) -> chạm đúng trần 80.0 (60 + 20)
        ConversationEntity conv = createDirectConversation(user1Id, user2Id, now.minusDays(1));
        DirectMessageEntity dmCrossing100m = new DirectMessageEntity(
                UUID.randomUUID(), conv.getId(), user1Id, null, "DM vượt 100p", null, null, now.minusMinutes(104)
        );
        dmCrossing100m.setRiskTier(RiskTier.HIGH.name());
        dmCrossing100m.setReviewStatus(ReviewStatus.QUEUED.name());
        dmCrossing100m.setPriorityScore(79.2);
        directMessageRepository.save(dmCrossing100m);

        // 5a. USER có report OPEN (30p -> computed = 25 + 25 + 6 = 56.0) nhưng đã có điểm cộng Lớp 4 = 70.0 -> không tụt xuống 56.0
        UUID boostedUserId = createUser("boosted_user_with_report", now.minusDays(10));
        UserEntity boostedUser = userRepository.findById(boostedUserId).orElseThrow();
        boostedUser.setReviewStatus(ReviewStatus.QUEUED.name());
        boostedUser.setPriorityScore(70.0);
        userRepository.save(boostedUser);
        insertOpenReport(EntityType.USER, boostedUserId, 0, reporterId, now.minusMinutes(30));

        // 5b. USER có report OPEN vừa vượt 100p (102p -> computed = 25 + 25 + 20 = 70.0) đang kẹt 69.0 -> chạm đúng trần 70.0
        UUID agingUserId = createUser("aging_user_with_report", now.minusDays(10));
        UserEntity agingUser = userRepository.findById(agingUserId).orElseThrow();
        agingUser.setReviewStatus(ReviewStatus.QUEUED.name());
        agingUser.setPriorityScore(69.0);
        userRepository.save(agingUser);
        insertOpenReport(EntityType.USER, agingUserId, 0, reporterId, now.minusMinutes(102));

        // 5c. USER QUEUED từ Lớp 4 không có report OPEN -> không bị quét thừa, giữ nguyên điểm 35.0
        UUID noReportUserId = createUser("layer4_user_no_report", now.minusDays(10));
        UserEntity noReportUser = userRepository.findById(noReportUserId).orElseThrow();
        noReportUser.setReviewStatus(ReviewStatus.QUEUED.name());
        noReportUser.setPriorityScore(35.0);
        userRepository.save(noReportUser);

        // 6a. GROUP QUEUED có report OPEN cách đây 40p (25 + 25 + 8 = 58.0) -> tăng từ 50.0 lên 58.0
        GroupEntity reportedGroup = new GroupEntity(
                UUID.randomUUID(), "Nhóm bị báo cáo", "Mô tả", null, GroupPrivacy.PUBLIC.name(), user1Id, now.minusDays(60)
        );
        reportedGroup.setReviewStatus(ReviewStatus.QUEUED.name());
        reportedGroup.setPriorityScore(50.0);
        groupRepository.save(reportedGroup);
        insertOpenReport(EntityType.GROUP, reportedGroup.getId(), 0, reporterId, now.minusMinutes(40));

        // 6b. GROUP APPEALED không có report OPEN -> không bị quét thừa, giữ nguyên điểm 70.0
        GroupEntity appealedGroupNoReport = new GroupEntity(
                UUID.randomUUID(), "Nhóm kháng nghị không có report OPEN", "Mô tả", null, GroupPrivacy.PUBLIC.name(), user1Id, now.minusDays(60)
        );
        appealedGroupNoReport.setReviewStatus(ReviewStatus.APPEALED.name());
        appealedGroupNoReport.setPriorityScore(70.0);
        groupRepository.save(appealedGroupNoReport);

        int updated = priorityScoreRefreshJob.refreshAgingScores(now);
        // Đúng 5 mục cần tăng điểm: postCrossing100m, commentCrossing100m, dmCrossing100m, agingUser, reportedGroup
        assertThat(updated).isEqualTo(5);

        assertThat(postRepository.findById(postCrossing100m.getId()).orElseThrow().getPriorityScore())
                .isCloseTo(45.0, within(0.01));
        assertThat(postRepository.findById(resolvedPost.getId()).orElseThrow().getPriorityScore())
                .isZero();
        assertThat(commentRepository.findById(commentCrossing100m.getId()).orElseThrow().getPriorityScore())
                .isCloseTo(75.0, within(0.01));
        assertThat(directMessageRepository.findById(dmCrossing100m.getId()).orElseThrow().getPriorityScore())
                .isCloseTo(80.0, within(0.01));
        assertThat(userRepository.findById(boostedUserId).orElseThrow().getPriorityScore())
                .isCloseTo(70.0, within(0.01));
        assertThat(userRepository.findById(agingUserId).orElseThrow().getPriorityScore())
                .isCloseTo(70.0, within(0.01));
        assertThat(userRepository.findById(noReportUserId).orElseThrow().getPriorityScore())
                .isCloseTo(35.0, within(0.01));
        assertThat(groupRepository.findById(reportedGroup.getId()).orElseThrow().getPriorityScore())
                .isCloseTo(58.0, within(0.01));
        assertThat(groupRepository.findById(appealedGroupNoReport.getId()).orElseThrow().getPriorityScore())
                .isCloseTo(70.0, within(0.01));
    }

    // =========================================================================
    // 10. Rollback Pha 3: tuyệt đối không ghi strike Lớp 3 & không phát sự kiện SSE
    // =========================================================================

    @Test
    void phase3Rollback_doesNotRecordStrikeOrEmitRealtimeEvents() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
        PostEntity post = createPost(user1Id, "Bài viết test rollback Pha 3", now);
        enqueuePostJob(post, now);

        List<ModerationJobEntity> claimed = moderationJobProcessor.claimNextBatch(1, now.plusSeconds(1));
        assertThat(claimed).hasSize(1);
        ModerationJobEntity claimedJob = claimed.getFirst();

        AiAdvisoryResponse highResponse = new AiAdvisoryResponse(
                "1.0",
                claimedJob.getRequestId().toString(),
                post.getId().toString(),
                "visobert-v1.1",
                "vi-lexicon-v1",
                0.41,
                0.84,
                "TOXIC",
                "FLAG",
                "advisory",
                null,
                false,
                List.of(),
                new AiSourceScoresDto(0.84, null, null, null),
                List.of(),
                List.of("directed_insult_candidate"),
                "Advisory",
                "2026-12-31T10:00:00Z"
        );

        transactionTemplate.executeWithoutResult(status -> {
            ModerationJobProcessor.CompletionOutcome outcome = moderationJobProcessor.completeSuccess(
                    claimedJob.getId(),
                    claimedJob.getClaimToken(),
                    highResponse,
                    now.plusSeconds(2)
            );
            assertThat(outcome).isEqualTo(ModerationJobProcessor.CompletionOutcome.APPLIED);
            status.setRollbackOnly();
        });

        // Chờ ngắn để đảm bảo không có @Async event nào chạy lạc sau rollback
        Thread.sleep(200);

        PostEntity reloaded = postRepository.findById(post.getId()).orElseThrow();
        assertThat(reloaded.getVisibilityStatus()).isEqualTo(VisibilityStatus.PUBLISHED.name());
        assertThat(reloaded.getReviewStatus()).isEqualTo(ReviewStatus.NOT_REQUIRED.name());

        Cache strikeCache = cacheManager.getCache(com.vikids.social.config.CacheConfig.CACHE_SPAM_STRIKES);
        assertThat(strikeCache).isNotNull();
        assertThat(strikeCache.get("strike:" + user1Id)).isNull();
        assertThat(realtimeSink.moderationEvents()).isEmpty();
        assertThat(realtimeSink.queueEvents()).isEmpty();
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private String loginAndGetToken(String username, String password) throws Exception {
        String body = objectMapper.writeValueAsString(Map.of(
                "usernameOrEmail", username,
                "password", password
        ));
        MvcResult result = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        return json.get("accessToken").asText();
    }

    private UUID createUser(String username, OffsetDateTime createdAt) {
        UUID id = UUID.randomUUID();
        UserEntity user = new UserEntity(id, username, username + "@vikids.local", "$2a$10$dummyhashfortestingonly12345678901234567890123456", createdAt);
        userRepository.save(user);
        jdbcTemplate.update("INSERT INTO profiles (user_id, display_name) VALUES (?, ?)", id, username);
        jdbcTemplate.update("INSERT INTO user_roles (user_id, role_code) VALUES (?, 'USER')", id);
        return id;
    }

    private PostEntity createPost(UUID authorId, String body, OffsetDateTime now) {
        return postRepository.save(new PostEntity(UUID.randomUUID(), authorId, null, null, body, null, null, now));
    }

    private CommentEntity createComment(UUID postId, UUID authorId, String body, OffsetDateTime now) {
        return commentRepository.save(new CommentEntity(
                UUID.randomUUID(), postId, null, authorId, body, 0, null, null, now
        ));
    }

    private MediaFileEntity createStoredMediaAttachedToPost(UUID uploaderId, UUID postId, String sha, OffsetDateTime now) {
        UUID mediaId = UUID.randomUUID();
        byte[] dummyImageBytes = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9};
        String storagePath = mediaStorageService.store(mediaId, "jpg", dummyImageBytes);
        createdStoragePaths.add(storagePath);
        MediaFileEntity media = new MediaFileEntity(
                mediaId, uploaderId, storagePath, "image/jpeg", dummyImageBytes.length, sha, now
        );
        media.setPostId(postId);
        return mediaFileRepository.save(media);
    }

    private ConversationEntity createDirectConversation(UUID u1, UUID u2, OffsetDateTime now) {
        ConversationEntity conv = new ConversationEntity(
                UUID.randomUUID(), ConversationType.DIRECT.name(), null, null, null, null, now
        );
        conversationRepository.save(conv);
        participantRepository.save(new ConversationParticipantEntity(conv.getId(), u1, ConversationRoleCode.MEMBER.name(), null, now));
        participantRepository.save(new ConversationParticipantEntity(conv.getId(), u2, ConversationRoleCode.MEMBER.name(), null, now));
        return conv;
    }

    private DirectMessageEntity createDirectMessageWithMedia(
            UUID conversationId,
            UUID senderId,
            String sha,
            OffsetDateTime now
    ) {
        UUID mediaId = UUID.randomUUID();
        byte[] dummyImageBytes = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xD9};
        String storagePath = mediaStorageService.store(mediaId, "jpg", dummyImageBytes);
        createdStoragePaths.add(storagePath);
        MediaFileEntity media = mediaFileRepository.save(new MediaFileEntity(
                mediaId, senderId, storagePath, "image/jpeg", dummyImageBytes.length, sha, now
        ));
        return directMessageRepository.save(new DirectMessageEntity(
                UUID.randomUUID(), conversationId, senderId, media.getId(), null, null, null, now
        ));
    }

    private void insertOpenReport(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            UUID reporterId,
            OffsetDateTime createdAt
    ) {
        jdbcTemplate.update(
                """
                INSERT INTO reports (id, entity_type, entity_id, content_revision, reporter_id, reason, status, created_at)
                VALUES (?, ?, ?, ?, ?, 'Báo cáo vi phạm', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                entityType.name(),
                entityId,
                contentRevision,
                reporterId,
                createdAt
        );
    }

    private ModerationJobEntity enqueuePostJob(PostEntity post, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForPost(post, now));
    }

    private ModerationJobEntity enqueueCommentJob(CommentEntity comment, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForComment(comment, now));
    }

    private ModerationJobEntity enqueueDirectMessageJob(DirectMessageEntity dm, OffsetDateTime now) {
        return transactionTemplate.execute(status -> enqueueService.enqueueForDirectMessage(dm, now));
    }

    private static AiAdvisoryResponse textAdvisory(
            AiModerationPayload payload,
            double score,
            String aiLabel,
            String suggestedAction,
            boolean repeatedHarassment,
            List<String> signals
    ) {
        return new AiAdvisoryResponse(
                "1.0",
                payload.requestId(),
                payload.contentId(),
                "visobert-v1.1",
                "vi-lexicon-v1",
                0.41,
                score,
                aiLabel,
                suggestedAction,
                "advisory",
                null,
                repeatedHarassment,
                List.of(),
                new AiSourceScoresDto(score, null, null, null),
                List.of(),
                signals,
                "Advisory",
                "2026-12-31T10:00:00Z"
        );
    }

    private static AiAdvisoryResponse multimodalAdvisory(
            AiModerationPayload payload,
            double score,
            String aiLabel,
            String suggestedAction,
            Double caption,
            Double ocr,
            Double visualNsfw,
            Double visualViolence,
            List<String> signals
    ) {
        return new AiAdvisoryResponse(
                "1.0",
                payload.requestId(),
                payload.contentId(),
                "visobert-multimodal-v1.0",
                "vi-lexicon-v1",
                0.41,
                score,
                aiLabel,
                suggestedAction,
                "advisory",
                null,
                false,
                List.of(),
                new AiSourceScoresDto(caption, ocr, visualNsfw, visualViolence),
                List.of(),
                signals,
                "Advisory multimodal",
                "2026-12-31T10:00:00Z"
        );
    }

    private void insertModerationClaim(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            UUID reviewerId,
            String previousReviewStatus,
            OffsetDateTime leaseUntil
    ) {
        jdbcTemplate.update(
                """
                INSERT INTO moderation_claims (entity_type, entity_id, content_revision, reviewer_id, previous_review_status, lease_until)
                VALUES (?, ?, ?, ?, ?, ?)
                """,
                entityType.name(),
                entityId,
                contentRevision,
                reviewerId,
                previousReviewStatus,
                leaseUntil
        );
    }

    private int countModerationClaims(EntityType entityType, UUID entityId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM moderation_claims WHERE entity_type = ? AND entity_id = ?",
                Integer.class,
                entityType.name(),
                entityId
        );
        return count != null ? count : 0;
    }

    private int countReportsByStatus(EntityType entityType, UUID entityId, String status) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM reports WHERE entity_type = ? AND entity_id = ? AND status = ?",
                Integer.class,
                entityType.name(),
                entityId,
                status
        );
        return count != null ? count : 0;
    }

    private void awaitQueueEventForEntity(EntityType entityType, UUID entityId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            boolean found = realtimeSink.queueEvents().stream()
                    .anyMatch(e -> entityType.name().equals(e.payload().entityType())
                            && entityId.equals(e.payload().entityId()));
            if (found) {
                return;
            }
            Thread.sleep(25);
        }
    }

    private void awaitRealtimeEventCount(int expectedModerationMin, int expectedQueueMin) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 3_000L;
        while (System.currentTimeMillis() < deadline) {
            if (realtimeSink.moderationEvents().size() >= expectedModerationMin
                    && realtimeSink.queueEvents().size() >= expectedQueueMin) {
                return;
            }
            Thread.sleep(25);
        }
    }

    private void clearAllCaches() {
        for (String name : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(name);
            if (cache != null) {
                cache.clear();
            }
        }
    }

    private void cleanupDatabase() {
        jdbcTemplate.execute("""
                TRUNCATE TABLE
                    ai_analyses,
                    moderation_jobs,
                    moderation_claims,
                    moderation_decisions,
                    reports,
                    appeals,
                    audit_logs,
                    comment_likes,
                    comments,
                    post_likes,
                    direct_messages,
                    conversation_participants,
                    conversations,
                    media_files,
                    posts,
                    group_members,
                    groups,
                    friendships,
                    profiles,
                    user_roles,
                    users
                CASCADE
                """);
    }
}
