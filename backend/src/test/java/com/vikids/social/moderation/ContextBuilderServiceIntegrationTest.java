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
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.service.MediaStorageService;
import com.vikids.social.moderation.ModerationDtos.AiContextCommentDto;
import com.vikids.social.moderation.ModerationDtos.AiContextMessageDto;
import com.vikids.social.moderation.ModerationDtos.AiMediaItemDto;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.ModerationDtos.BuiltModerationContext;
import com.vikids.social.moderation.entity.ModerationJobEntity;
import com.vikids.social.moderation.repository.ModerationJobRepository;
import com.vikids.social.moderation.worker.ContextBuilderService;
import com.vikids.social.post.PostEntity;
import com.vikids.social.post.PostRepository;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("local")
class ContextBuilderServiceIntegrationTest {

    @Autowired
    private ContextBuilderService contextBuilderService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DevDataSeeder devDataSeeder;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PostRepository postRepository;

    @Autowired
    private CommentRepository commentRepository;

    @Autowired
    private ConversationRepository conversationRepository;

    @Autowired
    private ConversationParticipantRepository conversationParticipantRepository;

    @Autowired
    private DirectMessageRepository directMessageRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private MediaStorageService mediaStorageService;

    @Autowired
    private ModerationJobRepository moderationJobRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CacheManager cacheManager;

    private UUID user1Id;
    private UUID user2Id;
    private UUID suspendedUserId;

    @BeforeEach
    void setUp() {
        cleanupDatabase();
        clearAllCaches();
        devDataSeeder.seedDefaultAccounts();

        user1Id = userRepository.findByUsernameIgnoreCase("user1").orElseThrow().getId();
        user2Id = userRepository.findByUsernameIgnoreCase("user2").orElseThrow().getId();

        suspendedUserId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UserEntity suspendedUser = new UserEntity(
                suspendedUserId,
                "suspended_kid",
                "suspended_kid@vikids.local",
                "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                now
        );
        suspendedUser.setStatus(UserStatus.SUSPENDED.name());
        userRepository.saveAndFlush(suspendedUser);
        jdbcTemplate.update(
                "INSERT INTO user_roles (user_id, role_code, assigned_at) VALUES (?, 'USER', ?)",
                suspendedUserId,
                now
        );
    }

    @AfterEach
    void tearDown() {
        cleanupDatabase();
        clearAllCaches();
    }

    // =========================================================================
    // 1. POST: raw text (không mask), @mention batch, 4 media_items, shared_post & JSON snake_case
    // =========================================================================

    @Test
    void buildContext_postWithMentionsMediaAndSharedPost_preservesRawTextAndSerializesSnakeCase() throws Exception {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 9, 0, 0, 0, ZoneOffset.UTC);

        // Bài viết gốc có từ thô tục nặng để xác minh không qua ProfanityMasker (RULE-A06)
        PostEntity originalPost = new PostEntity(
                UUID.randomUUID(),
                user2Id,
                null,
                null,
                "Bài gốc giữ nguyên vcl không bị che",
                null,
                null,
                baseTime
        );
        postRepository.saveAndFlush(originalPost);

        String rawShareBody = "Chia sẻ vcl tới @user2, @suspended_kid, @khongtontai, @user1. Email test@vikids.local và lặp @user2";
        PostEntity sharePost = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                originalPost.getId(),
                null,
                rawShareBody,
                null,
                null,
                baseTime.plusMinutes(5)
        );
        postRepository.saveAndFlush(sharePost);

        // Đính kèm 4 ảnh vào bài viết với created_at tăng dần
        List<MediaFileEntity> attachedMedia = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            UUID mediaId = UUID.randomUUID();
            String checksum = String.format("%064d", i + 1);
            MediaFileEntity media = new MediaFileEntity(
                    mediaId,
                    user1Id,
                    mediaId + ".jpg",
                    "image/jpeg",
                    1024L * (i + 1),
                    checksum,
                    baseTime.plusMinutes(5).plusSeconds(i)
            );
            media.setPostId(sharePost.getId());
            attachedMedia.add(mediaFileRepository.saveAndFlush(media));
        }

        ModerationJobEntity job = createAndSaveJob(EntityType.POST, sharePost.getId(), 1, 1, baseTime.plusMinutes(5));

        Optional<BuiltModerationContext> resultOpt = contextBuilderService.buildContext(job);
        assertThat(resultOpt).isPresent();

        BuiltModerationContext result = resultOpt.get();
        assertThat(result.isStale()).isFalse();
        assertThat(result.multimodal()).isTrue();
        assertThat(result.hasMediaResolutionError()).isFalse();
        assertThat(result.hasReportOrAppeal()).isFalse();

        AiModerationPayload payload = result.payload();
        assertThat(payload).isNotNull();
        assertThat(payload.schemaVersion()).isEqualTo("1.0");
        assertThat(payload.requestId()).isEqualTo(job.getRequestId().toString());
        assertThat(payload.entityType()).isEqualTo("POST");
        assertThat(payload.contentId()).isEqualTo(sharePost.getId().toString());
        assertThat(payload.contentRevision()).isEqualTo(1);
        assertThat(payload.text()).isEqualTo(rawShareBody);
        assertThat(payload.text()).doesNotContain("***");
        assertThat(payload.authorId()).isEqualTo(user1Id.toString());
        assertThat(payload.parentId()).isEqualTo(originalPost.getId().toString());
        assertThat(payload.parentText()).isEqualTo("Bài gốc giữ nguyên vcl không bị che");

        // Chỉ giữ ACTIVE user theo thứ tự xuất hiện, bỏ SUSPENDED, bỏ username không tồn tại, bỏ email và khử trùng
        assertThat(payload.mentionedUserIds())
                .containsExactly(user2Id.toString(), user1Id.toString());

        assertThat(payload.context()).isNotNull();
        assertThat(payload.context().postId()).isEqualTo(originalPost.getId().toString());
        assertThat(payload.context().postText()).isEqualTo("Bài gốc giữ nguyên vcl không bị che");
        assertThat(payload.context().recentComments()).isEmpty();
        assertThat(payload.context().conversationId()).isNull();
        assertThat(payload.context().recentMessages()).isEmpty();
        assertThat(payload.context().complete()).isTrue();

        assertThat(payload.mediaItems()).hasSize(4);
        for (int i = 0; i < 4; i++) {
            AiMediaItemDto item = payload.mediaItems().get(i);
            MediaFileEntity expected = attachedMedia.get(i);
            assertThat(item.mediaId()).isEqualTo(expected.getId().toString());
            assertThat(item.mediaType()).isEqualTo("IMAGE");
            assertThat(item.sha256Checksum()).isEqualTo(expected.getSha256Checksum());
            assertThat(item.localPath()).isEqualTo(mediaStorageService.resolveLocalPath(expected.getStoragePath()));
        }

        // Xác minh JSON serialize ra đúng chuẩn snake_case trong docs/04 Mục 9.2–9.3
        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(payload));
        assertThat(json.get("schema_version").asText()).isEqualTo("1.0");
        assertThat(json.get("request_id").asText()).isEqualTo(job.getRequestId().toString());
        assertThat(json.get("entity_type").asText()).isEqualTo("POST");
        assertThat(json.get("content_id").asText()).isEqualTo(sharePost.getId().toString());
        assertThat(json.get("content_revision").asInt()).isEqualTo(1);
        assertThat(json.get("text").asText()).isEqualTo(rawShareBody);
        assertThat(json.get("author_id").asText()).isEqualTo(user1Id.toString());
        assertThat(json.get("parent_id").asText()).isEqualTo(originalPost.getId().toString());
        assertThat(json.get("parent_text").asText()).isEqualTo("Bài gốc giữ nguyên vcl không bị che");
        assertThat(json.get("mentioned_user_ids")).hasSize(2);
        assertThat(json.get("timestamp").asText()).isEqualTo("2026-12-20T09:05:00Z");
        assertThat(json.get("context").get("post_id").asText()).isEqualTo(originalPost.getId().toString());
        assertThat(json.get("context").get("post_text").asText()).isEqualTo("Bài gốc giữ nguyên vcl không bị che");
        assertThat(json.get("context").get("recent_comments").isArray()).isTrue();
        assertThat(json.get("context").get("conversation_id").isNull()).isTrue();
        assertThat(json.get("context").get("recent_messages").isArray()).isTrue();
        assertThat(json.get("context").get("complete").asBoolean()).isTrue();
        assertThat(json.get("media_items")).hasSize(4);
        assertThat(json.get("media_items").get(0).get("media_id").asText())
                .isEqualTo(attachedMedia.get(0).getId().toString());
        assertThat(json.get("media_items").get(0).get("media_type").asText()).isEqualTo("IMAGE");
        assertThat(json.get("media_items").get(0).get("sha256_checksum").asText())
                .isEqualTo(attachedMedia.get(0).getSha256Checksum());
        assertThat(json.get("media_items").get(0).get("local_path").asText())
                .isEqualTo(mediaStorageService.resolveLocalPath(attachedMedia.get(0).getStoragePath()));
    }

    // =========================================================================
    // 2. COMMENT: cửa sổ tối đa 15 bình luận, parent ngoài cửa sổ 15 tin, bỏ DELETED_BY_AUTHOR & complete
    // =========================================================================

    @Test
    void buildContext_commentExceeding15WindowWithDistantParent_truncatesTo15AscendingAndMarksIncomplete() throws Exception {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 10, 0, 0, 0, ZoneOffset.UTC);

        PostEntity post = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                "Bài đăng gốc có chữ vkl nguyên bản",
                null,
                null,
                baseTime
        );
        postRepository.saveAndFlush(post);

        // Tạo 20 bình luận trước mục tiêu (c1..c20), trong đó c1 là bình luận cha nằm ngoài cửa sổ 15 tin
        List<CommentEntity> priorComments = new ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            CommentEntity c = new CommentEntity(
                    UUID.randomUUID(),
                    post.getId(),
                    null,
                    i % 2 == 0 ? user2Id : user1Id,
                    "Bình luận #" + i + (i == 1 ? " cha gốc đm nguyên bản" : " nội dung vcl"),
                    0,
                    null,
                    null,
                    baseTime.plusSeconds(i)
            );
            priorComments.add(commentRepository.saveAndFlush(c));
        }

        // Thêm 1 bình luận DELETED_BY_AUTHOR chen giữa (phải bị loại khỏi cửa sổ)
        CommentEntity deletedComment = new CommentEntity(
                UUID.randomUUID(),
                post.getId(),
                null,
                user2Id,
                "Bình luận đã xóa không được xuất hiện",
                0,
                null,
                null,
                baseTime.plusSeconds(21)
        );
        deletedComment.setVisibilityStatus(VisibilityStatus.DELETED_BY_AUTHOR.name());
        commentRepository.saveAndFlush(deletedComment);

        CommentEntity distantParent = priorComments.get(0); // c1
        CommentEntity targetComment = new CommentEntity(
                UUID.randomUUID(),
                post.getId(),
                distantParent.getId(),
                user2Id,
                "Trả lời @user1 đcm nguyên bản không che",
                1,
                null,
                null,
                baseTime.plusSeconds(25)
        );
        commentRepository.saveAndFlush(targetComment);

        // Thêm 1 bình luận ở tương lai (created_at > target) không được lọt vào cửa sổ
        CommentEntity futureComment = new CommentEntity(
                UUID.randomUUID(),
                post.getId(),
                null,
                user1Id,
                "Bình luận tương lai",
                0,
                null,
                null,
                baseTime.plusSeconds(30)
        );
        commentRepository.saveAndFlush(futureComment);

        ModerationJobEntity job = createAndSaveJob(EntityType.COMMENT, targetComment.getId(), 1, 1, baseTime.plusSeconds(25));

        Optional<BuiltModerationContext> resultOpt = contextBuilderService.buildContext(job);
        assertThat(resultOpt).isPresent();

        BuiltModerationContext result = resultOpt.get();
        assertThat(result.isStale()).isFalse();
        assertThat(result.multimodal()).isFalse();

        AiModerationPayload payload = result.payload();
        assertThat(payload.entityType()).isEqualTo("COMMENT");
        assertThat(payload.text()).isEqualTo("Trả lời @user1 đcm nguyên bản không che");
        assertThat(payload.text()).doesNotContain("***");
        assertThat(payload.mentionedUserIds()).containsExactly(user1Id.toString());

        // Bình luận cha c1 vẫn được nạp đầy đủ dù nằm ngoài cửa sổ 15 tin (c6..c20)
        assertThat(payload.parentId()).isEqualTo(distantParent.getId().toString());
        assertThat(payload.parentText()).isEqualTo("Bình luận #1 cha gốc đm nguyên bản");

        assertThat(payload.context().postId()).isEqualTo(post.getId().toString());
        assertThat(payload.context().postText()).isEqualTo("Bài đăng gốc có chữ vkl nguyên bản");
        assertThat(payload.context().complete()).isFalse();

        // Đúng 15 bình luận gần nhất (c6..c20) theo thứ tự thời gian tăng dần
        List<AiContextCommentDto> recent = payload.context().recentComments();
        assertThat(recent).hasSize(15);
        List<String> expectedIds = priorComments.subList(5, 20).stream()
                .map(c -> c.getId().toString())
                .toList();
        assertThat(recent.stream().map(AiContextCommentDto::commentId).toList())
                .containsExactlyElementsOf(expectedIds);
        assertThat(recent.stream().map(AiContextCommentDto::text).toList())
                .allMatch(text -> !text.contains("***") && !text.contains("đã xóa"));

        // Xác minh JSON serialize snake_case cho recent_comments[].comment_id
        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(payload));
        JsonNode firstRecentComment = json.get("context").get("recent_comments").get(0);
        assertThat(firstRecentComment.get("comment_id").asText()).isEqualTo(priorComments.get(5).getId().toString());
        assertThat(firstRecentComment.has("commentId")).isFalse();
        assertThat(firstRecentComment.get("author_id").asText()).isEqualTo(priorComments.get(5).getAuthorId().toString());
        assertThat(firstRecentComment.has("authorId")).isFalse();
        assertThat(firstRecentComment.has("parent_id")).isTrue();
        assertThat(firstRecentComment.has("parentId")).isFalse();
    }

    @Test
    void buildContext_commentWithin15Window_marksCompleteTrueAndFalseWhenParentDeleted() {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 11, 0, 0, 0, ZoneOffset.UTC);

        PostEntity post = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                "Bài viết bình thường",
                null,
                null,
                baseTime
        );
        postRepository.saveAndFlush(post);

        CommentEntity parent = new CommentEntity(
                UUID.randomUUID(),
                post.getId(),
                null,
                user1Id,
                "Bình luận cha hợp lệ",
                0,
                null,
                null,
                baseTime.plusSeconds(10)
        );
        commentRepository.saveAndFlush(parent);

        CommentEntity child = new CommentEntity(
                UUID.randomUUID(),
                post.getId(),
                parent.getId(),
                user2Id,
                "Phản hồi trong cửa sổ <= 15",
                1,
                null,
                null,
                baseTime.plusSeconds(20)
        );
        commentRepository.saveAndFlush(child);

        ModerationJobEntity job = createAndSaveJob(EntityType.COMMENT, child.getId(), 1, 1, baseTime.plusSeconds(20));

        // Khi cha còn tồn tại và <= 15 bình luận -> complete = true
        BuiltModerationContext completeResult = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(completeResult.payload().context().complete()).isTrue();
        assertThat(completeResult.payload().parentText()).isEqualTo("Bình luận cha hợp lệ");
        assertThat(completeResult.payload().context().recentComments())
                .extracting(AiContextCommentDto::commentId)
                .containsExactly(parent.getId().toString());

        // Khi bình luận cha bị DELETED_BY_AUTHOR -> parentText = null, bỏ khỏi recent_comments, complete = false
        parent.setVisibilityStatus(VisibilityStatus.DELETED_BY_AUTHOR.name());
        commentRepository.saveAndFlush(parent);

        BuiltModerationContext incompleteResult = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(incompleteResult.payload().parentId()).isEqualTo(parent.getId().toString());
        assertThat(incompleteResult.payload().parentText()).isNull();
        assertThat(incompleteResult.payload().context().recentComments()).isEmpty();
        assertThat(incompleteResult.payload().context().complete()).isFalse();
    }

    // =========================================================================
    // 3. DIRECT_MESSAGE & Chốt cứng RULE-S07 (không mở 10 tin khi chưa có Report/Appeal)
    // =========================================================================

    @Test
    void buildContext_directMessageAutoScanWithoutReportOrAppeal_keepsRecentMessagesStrictlyEmpty() {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 12, 0, 0, 0, ZoneOffset.UTC);
        UUID conversationId = createDirectConversation(baseTime);

        // Tạo 5 tin nhắn văn bản trước đó trong cùng hội thoại
        for (int i = 1; i <= 5; i++) {
            DirectMessageEntity earlier = new DirectMessageEntity(
                    UUID.randomUUID(),
                    conversationId,
                    i % 2 == 0 ? user2Id : user1Id,
                    null,
                    "Tin nhắn riêng tư #" + i,
                    null,
                    null,
                    baseTime.plusSeconds(i)
            );
            directMessageRepository.saveAndFlush(earlier);
        }

        UUID mediaId = UUID.randomUUID();
        String checksum = "a".repeat(64);
        MediaFileEntity chatImage = new MediaFileEntity(
                mediaId,
                user1Id,
                mediaId + ".png",
                "image/png",
                4096L,
                checksum,
                baseTime.plusSeconds(10)
        );
        mediaFileRepository.saveAndFlush(chatImage);

        DirectMessageEntity targetMessage = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                user1Id,
                mediaId,
                "Gửi ảnh vcl cho @user2",
                null,
                null,
                baseTime.plusSeconds(11)
        );
        directMessageRepository.saveAndFlush(targetMessage);

        ModerationJobEntity job = createAndSaveJob(
                EntityType.DIRECT_MESSAGE,
                targetMessage.getId(),
                1,
                1,
                baseTime.plusSeconds(11)
        );

        BuiltModerationContext result = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(result.isStale()).isFalse();
        assertThat(result.multimodal()).isTrue();
        assertThat(result.hasMediaResolutionError()).isFalse();
        assertThat(result.hasReportOrAppeal()).isFalse();

        AiModerationPayload payload = result.payload();
        assertThat(payload.entityType()).isEqualTo("DIRECT_MESSAGE");
        assertThat(payload.text()).isEqualTo("Gửi ảnh vcl cho @user2");
        assertThat(payload.text()).doesNotContain("***");
        assertThat(payload.mentionedUserIds()).containsExactly(user2Id.toString());

        // Chốt cứng RULE-S07: recent_messages BẮT BUỘC rỗng [] khi chưa có Report/Appeal
        assertThat(payload.context().conversationId()).isEqualTo(conversationId.toString());
        assertThat(payload.context().recentMessages()).isEmpty();
        assertThat(payload.context().complete()).isFalse();

        assertThat(payload.mediaItems()).hasSize(1);
        AiMediaItemDto item = payload.mediaItems().get(0);
        assertThat(item.mediaId()).isEqualTo(mediaId.toString());
        assertThat(item.mediaType()).isEqualTo("IMAGE");
        assertThat(item.sha256Checksum()).isEqualTo(checksum);
        assertThat(item.localPath()).isEqualTo(mediaStorageService.resolveLocalPath(chatImage.getStoragePath()));
    }

    @Test
    void buildContext_directMessageWithReport_opensMax10RecentMessagesAscendingWithHasMedia() throws Exception {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 13, 0, 0, 0, ZoneOffset.UTC);
        UUID conversationId = createDirectConversation(baseTime);

        // Tạo 14 tin nhắn hợp lệ trước mục tiêu (tin chẵn đính kèm ảnh để kiểm tra has_media)
        List<DirectMessageEntity> priorMessages = new ArrayList<>();
        for (int i = 1; i <= 14; i++) {
            UUID attachedMediaId = null;
            if (i % 2 == 0) {
                attachedMediaId = UUID.randomUUID();
                MediaFileEntity media = new MediaFileEntity(
                        attachedMediaId,
                        user2Id,
                        attachedMediaId + ".webp",
                        "image/webp",
                        2048L,
                        String.format("%064x", i + 100),
                        baseTime.plusSeconds(i)
                );
                mediaFileRepository.saveAndFlush(media);
            }
            DirectMessageEntity msg = new DirectMessageEntity(
                    UUID.randomUUID(),
                    conversationId,
                    i % 2 == 0 ? user2Id : user1Id,
                    attachedMediaId,
                    "Tin nhắn #" + i + " giữ nguyên vkl",
                    null,
                    null,
                    baseTime.plusSeconds(i)
            );
            priorMessages.add(directMessageRepository.saveAndFlush(msg));
        }

        // Thêm 1 tin nhắn đã xóa mềm (phải bị loại khỏi cửa sổ)
        DirectMessageEntity deletedMsg = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                user1Id,
                null,
                "Tin nhắn đã xóa",
                null,
                null,
                baseTime.plusSeconds(15)
        );
        deletedMsg.setVisibilityStatus(VisibilityStatus.DELETED_BY_AUTHOR.name());
        directMessageRepository.saveAndFlush(deletedMsg);

        DirectMessageEntity targetMessage = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                user1Id,
                null,
                "Tin bị báo cáo đcm @user2",
                null,
                null,
                baseTime.plusSeconds(20)
        );
        directMessageRepository.saveAndFlush(targetMessage);

        // Thêm 1 tin ở tương lai (không được lọt vào cửa sổ)
        DirectMessageEntity futureMsg = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                user2Id,
                null,
                "Tin nhắn tương lai",
                null,
                null,
                baseTime.plusSeconds(25)
        );
        directMessageRepository.saveAndFlush(futureMsg);

        // Ghi nhận 1 bản ghi reports cho DIRECT_MESSAGE mục tiêu để mở Cổng 2 theo RULE-S07
        jdbcTemplate.update(
                """
                INSERT INTO reports (id, entity_type, entity_id, content_revision, reporter_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, ?, 'Quấy rối trong tin nhắn', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                targetMessage.getId(),
                user2Id,
                baseTime.plusSeconds(21)
        );

        ModerationJobEntity job = createAndSaveJob(
                EntityType.DIRECT_MESSAGE,
                targetMessage.getId(),
                1,
                1,
                baseTime.plusSeconds(21)
        );

        BuiltModerationContext result = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(result.isStale()).isFalse();
        assertThat(result.multimodal()).isFalse();
        assertThat(result.hasReportOrAppeal()).isTrue();

        AiModerationPayload payload = result.payload();
        assertThat(payload.text()).isEqualTo("Tin bị báo cáo đcm @user2");
        assertThat(payload.text()).doesNotContain("***");
        assertThat(payload.context().conversationId()).isEqualTo(conversationId.toString());
        assertThat(payload.context().complete()).isFalse(); // 14 > 10

        List<AiContextMessageDto> recent = payload.context().recentMessages();
        assertThat(recent).hasSize(10);

        List<DirectMessageEntity> expectedWindow = priorMessages.subList(4, 14); // #5..#14
        assertThat(recent.stream().map(AiContextMessageDto::messageId).toList())
                .containsExactlyElementsOf(expectedWindow.stream().map(m -> m.getId().toString()).toList());
        for (int i = 0; i < 10; i++) {
            AiContextMessageDto dto = recent.get(i);
            DirectMessageEntity expected = expectedWindow.get(i);
            assertThat(dto.hasMedia()).isEqualTo(expected.getMediaId() != null);
            assertThat(dto.text()).isEqualTo(expected.getBody());
            assertThat(dto.text()).doesNotContain("***");
        }

        // Xác minh JSON serialize snake_case cho recent_messages[].{message_id, sender_id, has_media}
        JsonNode json = objectMapper.readTree(objectMapper.writeValueAsString(payload));
        JsonNode recentMessagesJson = json.get("context").get("recent_messages");
        assertThat(recentMessagesJson).hasSize(10);
        // Phần tử 0 là #5 (lẻ, has_media = false), phần tử 1 là #6 (chẵn, has_media = true)
        JsonNode msg5Json = recentMessagesJson.get(0);
        assertThat(msg5Json.get("message_id").asText()).isEqualTo(expectedWindow.get(0).getId().toString());
        assertThat(msg5Json.get("sender_id").asText()).isEqualTo(expectedWindow.get(0).getSenderId().toString());
        assertThat(msg5Json.get("has_media").asBoolean()).isFalse();
        assertThat(msg5Json.has("messageId")).isFalse();
        assertThat(msg5Json.has("senderId")).isFalse();
        assertThat(msg5Json.has("hasMedia")).isFalse();

        JsonNode msg6Json = recentMessagesJson.get(1);
        assertThat(msg6Json.get("message_id").asText()).isEqualTo(expectedWindow.get(1).getId().toString());
        assertThat(msg6Json.get("sender_id").asText()).isEqualTo(expectedWindow.get(1).getSenderId().toString());
        assertThat(msg6Json.get("has_media").asBoolean()).isTrue();
    }

    @Test
    void buildContext_directMessageWithAppealAndWithin10Messages_opensWindowAndMarksCompleteTrue() {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 14, 0, 0, 0, ZoneOffset.UTC);
        UUID conversationId = createDirectConversation(baseTime);

        List<DirectMessageEntity> priorMessages = new ArrayList<>();
        for (int i = 1; i <= 4; i++) {
            DirectMessageEntity msg = new DirectMessageEntity(
                    UUID.randomUUID(),
                    conversationId,
                    user2Id,
                    null,
                    "Ngữ cảnh kháng nghị #" + i,
                    null,
                    null,
                    baseTime.plusSeconds(i)
            );
            priorMessages.add(directMessageRepository.saveAndFlush(msg));
        }

        DirectMessageEntity targetMessage = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                user1Id,
                null,
                "Tin nhắn bị ẩn đã kháng nghị",
                null,
                null,
                baseTime.plusSeconds(10)
        );
        targetMessage.setVisibilityStatus(VisibilityStatus.HIDDEN.name());
        directMessageRepository.saveAndFlush(targetMessage);

        jdbcTemplate.update(
                """
                INSERT INTO appeals (
                    id, entity_type, entity_id, content_revision, appealed_decision_version,
                    author_id, reason, status, created_at
                )
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, 1, ?, 'AI nhận nhầm ngữ cảnh', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                targetMessage.getId(),
                user1Id,
                baseTime.plusSeconds(12)
        );

        ModerationJobEntity job = createAndSaveJob(
                EntityType.DIRECT_MESSAGE,
                targetMessage.getId(),
                1,
                1,
                baseTime.plusSeconds(12)
        );

        BuiltModerationContext result = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(result.hasReportOrAppeal()).isTrue();
        assertThat(result.payload().context().complete()).isTrue();
        assertThat(result.payload().context().recentMessages())
                .extracting(AiContextMessageDto::messageId)
                .containsExactlyElementsOf(priorMessages.stream().map(m -> m.getId().toString()).toList());
    }

    // =========================================================================
    // 4. Thực thể không tồn tại, DELETED_BY_AUTHOR & Stale Revision / Decision Guard
    // =========================================================================

    @Test
    void buildContext_missingDeletedOrStaleEntities_handlesSafelyWithoutThrowing() {
        OffsetDateTime now = OffsetDateTime.of(2026, 12, 20, 15, 0, 0, 0, ZoneOffset.UTC);

        // 4a. Thực thể không tồn tại (POST / COMMENT / DIRECT_MESSAGE) -> Optional.empty()
        ModerationJobEntity missingPostJob = createAndSaveJob(EntityType.POST, UUID.randomUUID(), 1, 1, now);
        ModerationJobEntity missingCommentJob = createAndSaveJob(EntityType.COMMENT, UUID.randomUUID(), 1, 1, now);
        ModerationJobEntity missingDmJob = createAndSaveJob(EntityType.DIRECT_MESSAGE, UUID.randomUUID(), 1, 1, now);

        assertThat(contextBuilderService.buildContext(missingPostJob)).isEmpty();
        assertThat(contextBuilderService.buildContext(missingCommentJob)).isEmpty();
        assertThat(contextBuilderService.buildContext(missingDmJob)).isEmpty();

        // 4b. Thực thể đã bị DELETED_BY_AUTHOR -> Optional.empty()
        PostEntity deletedPost = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                "Bài viết đã bị tác giả xóa",
                null,
                null,
                now
        );
        deletedPost.setVisibilityStatus(VisibilityStatus.DELETED_BY_AUTHOR.name());
        postRepository.saveAndFlush(deletedPost);
        ModerationJobEntity deletedPostJob = createAndSaveJob(EntityType.POST, deletedPost.getId(), 1, 1, now);
        assertThat(contextBuilderService.buildContext(deletedPostJob)).isEmpty();

        // 4c. Lệch content_revision -> trả cờ revisionMismatch = true, payload = null để P3-03/P3-04 bỏ qua STALE_IGNORED
        PostEntity editedPost = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                "Nội dung phiên bản 2",
                null,
                null,
                now
        );
        editedPost.setContentRevision(2);
        postRepository.saveAndFlush(editedPost);

        ModerationJobEntity staleRevJob = createAndSaveJob(EntityType.POST, editedPost.getId(), 1, 1, now);
        BuiltModerationContext staleRev = contextBuilderService.buildContext(staleRevJob).orElseThrow();
        assertThat(staleRev.isStale()).isTrue();
        assertThat(staleRev.revisionMismatch()).isTrue();
        assertThat(staleRev.decisionVersionMismatch()).isFalse();
        assertThat(staleRev.currentContentRevision()).isEqualTo(2);
        assertThat(staleRev.payload()).isNull();

        // 4d. Lệch expected_decision_version -> trả cờ decisionVersionMismatch = true
        editedPost.setDecisionVersion(2);
        postRepository.saveAndFlush(editedPost);
        ModerationJobEntity staleDecisionJob = createAndSaveJob(EntityType.POST, editedPost.getId(), 2, 1, now);
        BuiltModerationContext staleDecision = contextBuilderService.buildContext(staleDecisionJob).orElseThrow();
        assertThat(staleDecision.isStale()).isTrue();
        assertThat(staleDecision.revisionMismatch()).isFalse();
        assertThat(staleDecision.decisionVersionMismatch()).isTrue();
        assertThat(staleDecision.currentDecisionVersion()).isEqualTo(2);
        assertThat(staleDecision.payload()).isNull();
    }

    // =========================================================================
    // 5. @mention: chặn MODERATOR/ADMIN (RULE-S01), hỗn hợp hoa/thường & trần MAX_MENTIONS = 20
    // =========================================================================

    @Test
    void buildContext_mentions_excludesModeratorAndAdminSupportsMixedCaseAndCapsAt20() {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 16, 0, 0, 0, ZoneOffset.UTC);

        // 5a. @mod1 / @admin / @MOD2 không được giải vào mentioned_user_ids; @UsEr2 hỗn hợp hoa/thường vẫn giải đúng
        PostEntity roleFilterPost = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                "Nhắn @mod1 @admin @MOD2 @suspended_kid @UsEr2 và @uSeR1 cùng học bài",
                null,
                null,
                baseTime
        );
        postRepository.saveAndFlush(roleFilterPost);

        ModerationJobEntity roleFilterJob = createAndSaveJob(
                EntityType.POST, roleFilterPost.getId(), 1, 1, baseTime
        );
        BuiltModerationContext roleFilterCtx = contextBuilderService.buildContext(roleFilterJob).orElseThrow();
        assertThat(roleFilterCtx.payload().mentionedUserIds())
                .containsExactly(user2Id.toString(), user1Id.toString());

        // 5b. Vượt trần MAX_MENTIONS = 20: 22 tài khoản ACTIVE vai trò USER -> chỉ giải đúng 20 mention đầu tiên
        List<String> expectedFirst20Ids = new ArrayList<>();
        StringBuilder manyMentionsBody = new StringBuilder("Chào các bạn:");
        for (int i = 1; i <= 22; i++) {
            UUID kidId = UUID.randomUUID();
            String username = String.format("kid_cap_%02d", i);
            UserEntity kid = new UserEntity(
                    kidId,
                    username,
                    username + "@vikids.local",
                    "$2a$10$dummyhashdummyhashdummyhashdummyhashdummyhashdummyha",
                    baseTime
            );
            userRepository.saveAndFlush(kid);
            jdbcTemplate.update(
                    "INSERT INTO user_roles (user_id, role_code, assigned_at) VALUES (?, 'USER', ?)",
                    kidId,
                    baseTime
            );
            if (i <= ContextBuilderService.MAX_MENTIONS) {
                expectedFirst20Ids.add(kidId.toString());
            }
            manyMentionsBody.append(" @").append(i % 2 == 0 ? username.toUpperCase() : username);
        }

        PostEntity capPost = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                manyMentionsBody.toString(),
                null,
                null,
                baseTime.plusMinutes(1)
        );
        postRepository.saveAndFlush(capPost);

        ModerationJobEntity capJob = createAndSaveJob(
                EntityType.POST, capPost.getId(), 1, 1, baseTime.plusMinutes(1)
        );
        BuiltModerationContext capCtx = contextBuilderService.buildContext(capJob).orElseThrow();
        assertThat(capCtx.payload().mentionedUserIds())
                .hasSize(ContextBuilderService.MAX_MENTIONS)
                .containsExactlyElementsOf(expectedFirst20Ids);
    }

    // =========================================================================
    // 6. POST có sharedPost bị DELETED_BY_AUTHOR -> parentText = null & complete = false
    // =========================================================================

    @Test
    void buildContext_postWithDeletedSharedPost_setsParentTextNullAndMarksIncomplete() {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 17, 0, 0, 0, ZoneOffset.UTC);

        PostEntity deletedOriginal = new PostEntity(
                UUID.randomUUID(),
                user2Id,
                null,
                null,
                "Bài gốc đã bị tác giả xóa",
                null,
                null,
                baseTime
        );
        deletedOriginal.setVisibilityStatus(VisibilityStatus.DELETED_BY_AUTHOR.name());
        postRepository.saveAndFlush(deletedOriginal);

        PostEntity sharePost = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                deletedOriginal.getId(),
                null,
                "Chia sẻ bài viết cũ",
                null,
                null,
                baseTime.plusMinutes(2)
        );
        postRepository.saveAndFlush(sharePost);

        ModerationJobEntity job = createAndSaveJob(
                EntityType.POST, sharePost.getId(), 1, 1, baseTime.plusMinutes(2)
        );

        BuiltModerationContext result = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(result.isStale()).isFalse();
        assertThat(result.multimodal()).isFalse();
        assertThat(result.hasMediaResolutionError()).isFalse();
        assertThat(result.payload().parentId()).isEqualTo(deletedOriginal.getId().toString());
        assertThat(result.payload().parentText()).isNull();
        assertThat(result.payload().context().postId()).isEqualTo(deletedOriginal.getId().toString());
        assertThat(result.payload().context().postText()).isNull();
        assertThat(result.payload().context().complete()).isFalse();
    }

    // =========================================================================
    // 7. Biên chính xác = 15 bình luận trước và = 10 tin nhắn trước (complete = true, không off-by-one)
    // =========================================================================

    @Test
    void buildContext_exactWindowBoundaries_15CommentsAnd10MessagesMarkCompleteTrue() throws Exception {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 18, 0, 0, 0, ZoneOffset.UTC);

        // 7a. Đúng 15 bình luận trước mục tiêu -> recent_comments = 15, complete = true
        PostEntity post = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                "Bài viết kiểm tra biên đúng 15 bình luận",
                null,
                null,
                baseTime
        );
        postRepository.saveAndFlush(post);

        List<CommentEntity> exact15Comments = new ArrayList<>();
        for (int i = 1; i <= 15; i++) {
            CommentEntity c = new CommentEntity(
                    UUID.randomUUID(),
                    post.getId(),
                    null,
                    i % 2 == 0 ? user2Id : user1Id,
                    "Bình luận biên #" + i,
                    0,
                    null,
                    null,
                    baseTime.plusSeconds(i)
            );
            exact15Comments.add(commentRepository.saveAndFlush(c));
        }

        CommentEntity targetComment = new CommentEntity(
                UUID.randomUUID(),
                post.getId(),
                null,
                user2Id,
                "Bình luận thứ 16 mục tiêu",
                0,
                null,
                null,
                baseTime.plusSeconds(20)
        );
        commentRepository.saveAndFlush(targetComment);

        ModerationJobEntity commentJob = createAndSaveJob(
                EntityType.COMMENT, targetComment.getId(), 1, 1, baseTime.plusSeconds(20)
        );
        BuiltModerationContext commentResult = contextBuilderService.buildContext(commentJob).orElseThrow();
        assertThat(commentResult.payload().context().complete()).isTrue();
        assertThat(commentResult.payload().context().recentComments())
                .hasSize(15)
                .extracting(AiContextCommentDto::commentId)
                .containsExactlyElementsOf(exact15Comments.stream().map(c -> c.getId().toString()).toList());

        JsonNode commentJson = objectMapper.readTree(objectMapper.writeValueAsString(commentResult.payload()));
        assertThat(commentJson.get("context").get("complete").asBoolean()).isTrue();
        assertThat(commentJson.get("context").get("recent_comments")).hasSize(15);
        assertThat(commentJson.get("context").get("recent_comments").get(14).get("comment_id").asText())
                .isEqualTo(exact15Comments.get(14).getId().toString());

        // 7b. Đúng 10 tin nhắn trước mục tiêu (có Report) -> recent_messages = 10, complete = true
        UUID conversationId = createDirectConversation(baseTime);
        List<DirectMessageEntity> exact10Messages = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            DirectMessageEntity m = new DirectMessageEntity(
                    UUID.randomUUID(),
                    conversationId,
                    i % 2 == 0 ? user2Id : user1Id,
                    null,
                    "Tin nhắn biên #" + i,
                    null,
                    null,
                    baseTime.plusSeconds(i)
            );
            exact10Messages.add(directMessageRepository.saveAndFlush(m));
        }

        DirectMessageEntity targetMessage = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                user1Id,
                null,
                "Tin nhắn thứ 11 bị báo cáo",
                null,
                null,
                baseTime.plusSeconds(20)
        );
        directMessageRepository.saveAndFlush(targetMessage);

        jdbcTemplate.update(
                """
                INSERT INTO reports (id, entity_type, entity_id, content_revision, reporter_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, ?, 'Báo cáo kiểm tra biên 10 tin', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                targetMessage.getId(),
                user2Id,
                baseTime.plusSeconds(21)
        );

        ModerationJobEntity dmJob = createAndSaveJob(
                EntityType.DIRECT_MESSAGE, targetMessage.getId(), 1, 1, baseTime.plusSeconds(21)
        );
        BuiltModerationContext dmResult = contextBuilderService.buildContext(dmJob).orElseThrow();
        assertThat(dmResult.hasReportOrAppeal()).isTrue();
        assertThat(dmResult.payload().context().complete()).isTrue();
        assertThat(dmResult.payload().context().recentMessages())
                .hasSize(10)
                .extracting(AiContextMessageDto::messageId)
                .containsExactlyElementsOf(exact10Messages.stream().map(m -> m.getId().toString()).toList());

        JsonNode dmJson = objectMapper.readTree(objectMapper.writeValueAsString(dmResult.payload()));
        assertThat(dmJson.get("context").get("complete").asBoolean()).isTrue();
        assertThat(dmJson.get("context").get("recent_messages")).hasSize(10);
        assertThat(dmJson.get("context").get("recent_messages").get(9).get("message_id").asText())
                .isEqualTo(exact10Messages.get(9).getId().toString());
        assertThat(dmJson.get("context").get("recent_messages").get(9).get("sender_id").asText())
                .isEqualTo(exact10Messages.get(9).getSenderId().toString());
        assertThat(dmJson.get("context").get("recent_messages").get(9).get("has_media").asBoolean()).isFalse();
    }

    // =========================================================================
    // 8. DIRECT_MESSAGE chỉ có ảnh (body = null) trong nhóm chat GROUP (trước & sau Report)
    // =========================================================================

    @Test
    void buildContext_groupChatImageOnlyMessage_enforcesPrivacyBeforeReportAndOpensContextAfterReport() {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 19, 0, 0, 0, ZoneOffset.UTC);
        UUID groupConversationId = createGroupConversation("Nhóm ôn thi Toán", baseTime);

        List<DirectMessageEntity> priorMessages = new ArrayList<>();
        for (int i = 1; i <= 3; i++) {
            DirectMessageEntity msg = new DirectMessageEntity(
                    UUID.randomUUID(),
                    groupConversationId,
                    i % 2 == 0 ? user2Id : user1Id,
                    null,
                    "Tin nhắn nhóm #" + i,
                    null,
                    null,
                    baseTime.plusSeconds(i)
            );
            priorMessages.add(directMessageRepository.saveAndFlush(msg));
        }

        UUID imageId = UUID.randomUUID();
        MediaFileEntity groupImage = new MediaFileEntity(
                imageId,
                user1Id,
                imageId + ".png",
                "image/png",
                3072L,
                "b".repeat(64),
                baseTime.plusSeconds(10)
        );
        mediaFileRepository.saveAndFlush(groupImage);

        // Tin nhắn chỉ có ảnh (body = null) trong nhóm chat GROUP
        DirectMessageEntity imageOnlyMsg = new DirectMessageEntity(
                UUID.randomUUID(),
                groupConversationId,
                user1Id,
                imageId,
                null,
                null,
                null,
                baseTime.plusSeconds(11)
        );
        directMessageRepository.saveAndFlush(imageOnlyMsg);

        ModerationJobEntity job = createAndSaveJob(
                EntityType.DIRECT_MESSAGE, imageOnlyMsg.getId(), 1, 1, baseTime.plusSeconds(11)
        );

        // 8a. Chưa có Report/Appeal -> giữ recent_messages rỗng [] theo RULE-S07
        BuiltModerationContext beforeReport = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(beforeReport.isStale()).isFalse();
        assertThat(beforeReport.multimodal()).isTrue();
        assertThat(beforeReport.hasMediaResolutionError()).isFalse();
        assertThat(beforeReport.hasReportOrAppeal()).isFalse();
        assertThat(beforeReport.payload().text()).isEmpty();
        assertThat(beforeReport.payload().mediaItems()).hasSize(1);
        assertThat(beforeReport.payload().mediaItems().get(0).mediaId()).isEqualTo(imageId.toString());
        assertThat(beforeReport.payload().context().conversationId()).isEqualTo(groupConversationId.toString());
        assertThat(beforeReport.payload().context().recentMessages()).isEmpty();
        assertThat(beforeReport.payload().context().complete()).isFalse();

        // 8b. Khi có Report -> mở đúng 3 tin nhắn trước đó trong nhóm chat & complete = true
        jdbcTemplate.update(
                """
                INSERT INTO reports (id, entity_type, entity_id, content_revision, reporter_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, ?, 'Ảnh không phù hợp trong nhóm chat', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                imageOnlyMsg.getId(),
                user2Id,
                baseTime.plusSeconds(15)
        );

        BuiltModerationContext afterReport = contextBuilderService.buildContext(job).orElseThrow();
        assertThat(afterReport.isStale()).isFalse();
        assertThat(afterReport.multimodal()).isTrue();
        assertThat(afterReport.hasMediaResolutionError()).isFalse();
        assertThat(afterReport.hasReportOrAppeal()).isTrue();
        assertThat(afterReport.payload().text()).isEmpty();
        assertThat(afterReport.payload().mediaItems()).hasSize(1);
        assertThat(afterReport.payload().context().complete()).isTrue();
        assertThat(afterReport.payload().context().recentMessages())
                .extracting(AiContextMessageDto::messageId)
                .containsExactlyElementsOf(priorMessages.stream().map(m -> m.getId().toString()).toList());
    }

    // =========================================================================
    // 9. Lỗi phân giải storagePath (Path Traversal): hạ complete = false, giữ multimodal = true & hasMediaResolutionError = true
    // =========================================================================

    @Test
    void buildContext_invalidMediaStoragePath_keepsMultimodalTrueSetsResolutionErrorAndMarksIncomplete() {
        OffsetDateTime baseTime = OffsetDateTime.of(2026, 12, 20, 20, 0, 0, 0, ZoneOffset.UTC);

        // 9a. POST có 1 ảnh chứa storagePath không hợp lệ (../escape-post.jpg) -> không định tuyến nhầm sang text-only
        PostEntity postWithBadMedia = new PostEntity(
                UUID.randomUUID(),
                user1Id,
                null,
                null,
                "Bài viết kèm ảnh bị lỗi đường dẫn",
                null,
                null,
                baseTime
        );
        postRepository.saveAndFlush(postWithBadMedia);

        MediaFileEntity badPostMedia = new MediaFileEntity(
                UUID.randomUUID(),
                user1Id,
                "../escape-post.jpg",
                "image/jpeg",
                1024L,
                "c".repeat(64),
                baseTime
        );
        badPostMedia.setPostId(postWithBadMedia.getId());
        mediaFileRepository.saveAndFlush(badPostMedia);

        ModerationJobEntity postJob = createAndSaveJob(
                EntityType.POST, postWithBadMedia.getId(), 1, 1, baseTime
        );
        BuiltModerationContext postResult = contextBuilderService.buildContext(postJob).orElseThrow();
        assertThat(postResult.multimodal()).isTrue();
        assertThat(postResult.hasMediaResolutionError()).isTrue();
        assertThat(postResult.payload().mediaItems()).isEmpty();
        assertThat(postResult.payload().context().complete()).isFalse();

        // 9b. DIRECT_MESSAGE có mediaId với storagePath không hợp lệ (../escape-dm.png) kể cả khi có Report
        UUID conversationId = createDirectConversation(baseTime);
        UUID badDmMediaId = UUID.randomUUID();
        MediaFileEntity badDmMedia = new MediaFileEntity(
                badDmMediaId,
                user1Id,
                "../escape-dm.png",
                "image/png",
                2048L,
                "d".repeat(64),
                baseTime.plusSeconds(5)
        );
        mediaFileRepository.saveAndFlush(badDmMedia);

        DirectMessageEntity dmWithBadMedia = new DirectMessageEntity(
                UUID.randomUUID(),
                conversationId,
                user1Id,
                badDmMediaId,
                null,
                null,
                null,
                baseTime.plusSeconds(6)
        );
        directMessageRepository.saveAndFlush(dmWithBadMedia);

        jdbcTemplate.update(
                """
                INSERT INTO reports (id, entity_type, entity_id, content_revision, reporter_id, reason, status, created_at)
                VALUES (?, 'DIRECT_MESSAGE', ?, 1, ?, 'Báo cáo ảnh lỗi đường dẫn', 'OPEN', ?)
                """,
                UUID.randomUUID(),
                dmWithBadMedia.getId(),
                user2Id,
                baseTime.plusSeconds(7)
        );

        ModerationJobEntity dmJob = createAndSaveJob(
                EntityType.DIRECT_MESSAGE, dmWithBadMedia.getId(), 1, 1, baseTime.plusSeconds(7)
        );
        BuiltModerationContext dmResult = contextBuilderService.buildContext(dmJob).orElseThrow();
        assertThat(dmResult.multimodal()).isTrue();
        assertThat(dmResult.hasMediaResolutionError()).isTrue();
        assertThat(dmResult.hasReportOrAppeal()).isTrue();
        assertThat(dmResult.payload().mediaItems()).isEmpty();
        assertThat(dmResult.payload().context().complete()).isFalse();
    }

    // =========================================================================
    // Helpers
    // =========================================================================

    private UUID createDirectConversation(OffsetDateTime now) {
        UUID conversationId = UUID.randomUUID();
        ConversationEntity conversation = new ConversationEntity(
                conversationId,
                ConversationType.DIRECT.name(),
                null,
                null,
                user1Id,
                now,
                now
        );
        conversationRepository.saveAndFlush(conversation);
        conversationParticipantRepository.saveAndFlush(new ConversationParticipantEntity(
                conversationId,
                user1Id,
                ConversationRoleCode.MEMBER.name(),
                now,
                now
        ));
        conversationParticipantRepository.saveAndFlush(new ConversationParticipantEntity(
                conversationId,
                user2Id,
                ConversationRoleCode.MEMBER.name(),
                now,
                now
        ));
        return conversationId;
    }

    private UUID createGroupConversation(String groupName, OffsetDateTime now) {
        UUID conversationId = UUID.randomUUID();
        ConversationEntity conversation = new ConversationEntity(
                conversationId,
                ConversationType.GROUP.name(),
                groupName,
                null,
                user1Id,
                now,
                now
        );
        conversationRepository.saveAndFlush(conversation);
        conversationParticipantRepository.saveAndFlush(new ConversationParticipantEntity(
                conversationId,
                user1Id,
                ConversationRoleCode.OWNER.name(),
                now,
                now
        ));
        conversationParticipantRepository.saveAndFlush(new ConversationParticipantEntity(
                conversationId,
                user2Id,
                ConversationRoleCode.MEMBER.name(),
                now,
                now
        ));
        return conversationId;
    }

    private ModerationJobEntity createAndSaveJob(
            EntityType entityType,
            UUID entityId,
            int contentRevision,
            int expectedDecisionVersion,
            OffsetDateTime now
    ) {
        ModerationJobEntity job = new ModerationJobEntity(
                UUID.randomUUID(),
                UUID.randomUUID(),
                entityType.name(),
                entityId,
                contentRevision,
                expectedDecisionVersion,
                "v1.0",
                now
        );
        return moderationJobRepository.saveAndFlush(job);
    }

    private void cleanupDatabase() {
        jdbcTemplate.execute("DELETE FROM audit_logs");
        jdbcTemplate.execute("DELETE FROM appeals");
        jdbcTemplate.execute("DELETE FROM reports");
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

    private void clearAllCaches() {
        for (String cacheName : cacheManager.getCacheNames()) {
            Cache cache = cacheManager.getCache(cacheName);
            if (cache != null) {
                cache.clear();
            }
        }
    }
}
