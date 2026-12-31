package com.vikids.social.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.DevDataSeeder;
import com.vikids.social.friendship.FriendshipId;
import com.vikids.social.media.entity.MediaFileEntity;
import com.vikids.social.media.repository.MediaFileRepository;
import com.vikids.social.media.service.MediaStorageService;
import com.vikids.social.moderation.ModerationDtos.AiAdvisoryResponse;
import com.vikids.social.moderation.ModerationDtos.AiModerationPayload;
import com.vikids.social.moderation.ModerationDtos.AiSourceScoresDto;
import com.vikids.social.moderation.worker.AiModerationClient;
import com.vikids.social.moderation.worker.ModerationWorker;
import com.vikids.social.realtime.SseDtos.QueueItemAssignedSsePayload;
import com.vikids.social.user.UserEntity;
import com.vikids.social.user.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("local")
class SseRealtimeIntegrationTest {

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
    private MediaStorageService mediaStorageService;

    @Autowired
    private RbacPermissionService rbacPermissionService;

    @Autowired
    private SseBroadcaster sseBroadcaster;

    @Autowired
    private ModerationWorker moderationWorker;

    @Autowired
    private CacheManager cacheManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @MockitoBean
    private AiModerationClient aiModerationClient;

    private UUID user1Id;
    private UUID user2Id;
    private UUID mod1Id;
    private UUID mod2Id;
    private UUID adminId;

    private String user1Token;
    private String user2Token;
    private String mod1Token;
    private String mod2Token;
    private String adminToken;

    private final List<String> storedMediaPaths = new java.util.ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        Mockito.reset(aiModerationClient);
        sseBroadcaster.shutdownAll();
        clearAllCaches();
        cleanDatabase();

        devDataSeeder.seedDefaultAccounts();

        user1Id = findUserId("user1");
        user2Id = findUserId("user2");
        mod1Id = findUserId("mod1");
        mod2Id = findUserId("mod2");
        adminId = findUserId("admin");

        user1Token = loginAndGetToken("user1", "User1234!");
        user2Token = loginAndGetToken("user2", "User1234!");
        mod1Token = loginAndGetToken("mod1", "Mod12345!");
        mod2Token = loginAndGetToken("mod2", "Mod12345!");
        adminToken = loginAndGetToken("admin", "Admin123!");
    }

    @AfterEach
    void tearDown() {
        sseBroadcaster.shutdownAll();
        clearAllCaches();
        for (String path : storedMediaPaths) {
            try {
                mediaStorageService.deleteIfExists(path);
            } catch (Exception ignored) {
            }
        }
        storedMediaPaths.clear();
    }

    @Test
    void oneTimeTicket_enforcesAuthAtomicSingleUseAndFailClosedOnSuspendedOrInvalid() throws Exception {
        // 1. Guest không được xin ticket -> 401 UNAUTHORIZED
        mockMvc.perform(post("/api/v1/events/ticket"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // 2. Cả 3 vai trò USER, MODERATOR, ADMIN đều xin được one-time ticket TTL 60s
        String userTicket = issueSseTicket(user1Token);
        String modTicket = issueSseTicket(mod1Token);
        String adminTicket = issueSseTicket(adminToken);

        assertThat(UUID.fromString(userTicket)).isNotNull();
        assertThat(UUID.fromString(modTicket)).isNotNull();
        assertThat(UUID.fromString(adminTicket)).isNotNull();

        // 3. Mở GET /api/v1/events/stream?ticket=<valid> lần 1 thành công (không cần Authorization header)
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", userTicket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, containsString(MediaType.TEXT_EVENT_STREAM_VALUE)))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-cache")))
                .andExpect(header().string("X-Accel-Buffering", "no"));

        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isEqualTo(1);

        // 4. Dùng lại đúng ticket lần 2 -> 401 UNAUTHORIZED (tiêu thụ 1 lần nguyên tử, kể cả khi gửi Accept: text/event-stream)
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", userTicket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // 5. Thiếu / rỗng / sai định dạng / không tồn tại -> 401 UNAUTHORIZED
        mockMvc.perform(get("/api/v1/events/stream").accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", "   ")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", "not-a-valid-uuid")
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", UUID.randomUUID().toString())
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // 6. Ticket hết hạn trong Cache (mô phỏng eviction/TTL hết hạn) -> 401 UNAUTHORIZED
        Cache ticketCache = cacheManager.getCache(CacheConfig.CACHE_SSE_TICKETS);
        assertThat(ticketCache).isNotNull();
        ticketCache.evict(adminTicket);
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", adminTicket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));

        // 7. User bị chuyển SUSPENDED sau khi xin ticket -> 401 UNAUTHORIZED
        UserEntity mod1 = userRepository.findById(mod1Id).orElseThrow();
        mod1.setStatus(UserStatus.SUSPENDED.name());
        userRepository.saveAndFlush(mod1);
        rbacPermissionService.evictUserAuthState(mod1Id);

        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", modTicket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        assertThat(sseBroadcaster.getActiveConnectionCount(mod1Id)).isZero();
    }

    @Test
    void maxFiveConcurrentConnections_blocksSixthWith429AndRetryAfter_andDisconnectFreesSlots() throws Exception {
        for (int i = 0; i < 5; i++) {
            String ticket = issueSseTicket(user1Token);
            mockMvc.perform(get("/api/v1/events/stream")
                            .param("ticket", ticket)
                            .accept(MediaType.TEXT_EVENT_STREAM))
                    .andExpect(status().isOk())
                    .andExpect(request().asyncStarted());
        }
        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isEqualTo(5);

        // Kết nối thứ 6 bị chặn cứng 429 TOO_MANY_REQUESTS kèm Retry-After
        String sixthTicket = issueSseTicket(user1Token);
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", sixthTicket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists(HttpHeaders.RETRY_AFTER))
                .andExpect(jsonPath("$.error").value("TOO_MANY_REQUESTS"));
        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isEqualTo(5);

        // Đóng toàn bộ kết nối đang mở -> disconnectUser trả 5, count = 0 và mở mới thành công
        assertThat(sseBroadcaster.disconnectUser(user1Id)).isEqualTo(5);
        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isZero();
        assertThat(sseBroadcaster.hasActiveConnection(user1Id)).isFalse();

        String reopenedTicket = issueSseTicket(user1Token);
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", reopenedTicket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted());
        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isEqualTo(1);
    }

    @Test
    void endToEnd_chatModerationWorkerHeartbeatAndRoleChangeDisconnect_isolateThreeRolesStrictly() throws Exception {
        // Mở luồng SSE thực tế qua HTTP cho cả 3 vai trò độc lập: user1, user2, mod1, mod2, admin
        MvcResult user1Stream = openSseStream(user1Token);
        MvcResult user2Stream = openSseStream(user2Token);
        MvcResult mod1Stream = openSseStream(mod1Token);
        MvcResult mod2Stream = openSseStream(mod2Token);
        MvcResult adminStream = openSseStream(adminToken);

        // 1. Tạo quan hệ bạn bè ACCEPTED giữa user1 và user2, mở phòng chat DIRECT và gửi tin nhắn văn bản
        establishAcceptedFriendship(user1Id, user2Id);
        MvcResult convRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "DIRECT",
                                "participantId", user2Id
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID conversationId = UUID.fromString(
                objectMapper.readTree(convRes.getResponse().getContentAsString()).get("id").asText()
        );

        MvcResult msgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Xin chào user2"))))
                .andExpect(status().isCreated())
                .andReturn();
        String textMessageId = objectMapper.readTree(msgRes.getResponse().getContentAsString()).get("id").asText();

        // Chờ @Async ChatRealtimeDispatcher đẩy dm.message_received tới user2 qua SseBroadcaster
        awaitStreamContains(user2Stream, "event:dm.message_received");
        String user2AfterDm = streamBody(user2Stream);
        assertThat(user2AfterDm).contains(textMessageId);
        assertThat(user2AfterDm).contains("Xin chào user2");

        // Người gửi (user1), MODERATOR và ADMIN tuyệt đối KHÔNG nhận dm.message_received
        assertThat(streamBody(user1Stream)).doesNotContain("event:dm.message_received");
        assertThat(streamBody(mod1Stream)).doesNotContain("event:dm.message_received");
        assertThat(streamBody(adminStream)).doesNotContain("event:dm.message_received");

        // 2. Đăng bài viết của user1 và chạy ModerationWorker chấm HIGH thuần văn bản -> PUBLISHED_FLAGGED + QUEUED
        MvcResult postRes = mockMvc.perform(post("/api/v1/posts")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("body", "Bài viết test realtime moderation"))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID postId = UUID.fromString(
                objectMapper.readTree(postRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Gửi thêm tin nhắn có ảnh trong chat để kiểm chứng moderation.updated cho DIRECT_MESSAGE tới cả user1 & user2
        UUID chatMediaId = insertStoredMedia(user1Id);
        MvcResult imageMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", conversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Ảnh thử nghiệm",
                                "mediaId", chatMediaId
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID imageMessageId = UUID.fromString(
                objectMapper.readTree(imageMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    if (EntityType.DIRECT_MESSAGE.name().equals(payload.entityType())) {
                        return new AiAdvisoryResponse(
                                "1.0",
                                payload.requestId(),
                                payload.contentId(),
                                "clip-v1",
                                "vi-lexicon-v1",
                                0.41,
                                0.78,
                                "NSFW",
                                "HOLD",
                                "advisory",
                                null,
                                false,
                                List.of(),
                                new AiSourceScoresDto(0.10, 0.10, 0.78, 0.05),
                                List.of(),
                                List.of("nsfw_detected"),
                                "Ảnh chat mức HIGH",
                                OffsetDateTime.now(ZoneOffset.UTC).toString()
                        );
                    }
                    return new AiAdvisoryResponse(
                            "1.0",
                            payload.requestId(),
                            payload.contentId(),
                            "visobert-v1.1",
                            "vi-lexicon-v1",
                            0.41,
                            0.78,
                            "TOXIC",
                            "FLAG",
                            "advisory",
                            null,
                            false,
                            List.of(),
                            new AiSourceScoresDto(0.78, null, null, null),
                            List.of(),
                            List.of("directed_insult_candidate"),
                            "Bài viết mức HIGH",
                            OffsetDateTime.now(ZoneOffset.UTC).toString()
                    );
                });

        int processed = moderationWorker.pollOnceAndAwait(OffsetDateTime.now(ZoneOffset.UTC));
        assertThat(processed).isEqualTo(2);

        // Chờ @Async ModerationRealtimeEventPublisher đẩy moderation.updated & queue.item_updated
        awaitStreamContains(user1Stream, postId.toString());
        awaitStreamContains(user1Stream, imageMessageId.toString());
        awaitStreamContains(user2Stream, imageMessageId.toString());
        awaitStreamContains(mod1Stream, postId.toString());
        awaitStreamContains(adminStream, "event:queue.item_updated");

        // Xác minh lọc 3 vai trò độc lập trên wire format SSE thật:
        String u1Wire = streamBody(user1Stream);
        String u2Wire = streamBody(user2Stream);
        String mod1Wire = streamBody(mod1Stream);
        String mod2Wire = streamBody(mod2Stream);
        String adminWire = streamBody(adminStream);

        // USER (user1): nhận moderation.updated của bài viết + ảnh chat; KHÔNG nhận queue.item_updated / queue.item_assigned
        assertThat(u1Wire).contains("event:moderation.updated");
        assertThat(u1Wire).contains(postId.toString());
        assertThat(u1Wire).contains(imageMessageId.toString());
        assertThat(u1Wire).doesNotContain("event:queue.item_updated");
        assertThat(u1Wire).doesNotContain("event:queue.item_assigned");

        // USER (user2): nhận moderation.updated của ảnh chat trong phòng chung; KHÔNG nhận moderation.updated của bài viết user1 hay queue events
        assertThat(u2Wire).contains("event:moderation.updated");
        assertThat(u2Wire).contains(imageMessageId.toString());
        assertThat(u2Wire).doesNotContain(postId.toString());
        assertThat(u2Wire).doesNotContain("event:queue.item_updated");
        assertThat(u2Wire).doesNotContain("event:queue.item_assigned");

        // MODERATOR: nhận đầy đủ queue.item_updated (có entityId & priorityScore); KHÔNG nhận moderation.updated / dm.message_received
        assertThat(mod1Wire).contains("event:queue.item_updated");
        assertThat(mod1Wire).contains(postId.toString());
        assertThat(mod1Wire).contains("\"priorityScore\"");
        assertThat(mod1Wire).doesNotContain("event:moderation.updated");
        assertThat(mod1Wire).doesNotContain("event:dm.message_received");
        assertThat(mod2Wire).contains("event:queue.item_updated");

        // ADMIN: chỉ nhận bản tóm tắt chỉ số trên queue.item_updated — KHÔNG chứa entityId/priorityScore, KHÔNG nhận moderation.updated/dm.message_received/queue.item_assigned
        assertThat(adminWire).contains("event:queue.item_updated");
        assertThat(adminWire).doesNotContain(postId.toString());
        assertThat(adminWire).doesNotContain(imageMessageId.toString());
        assertThat(adminWire).doesNotContain("\"priorityScore\"");
        assertThat(adminWire).doesNotContain("event:moderation.updated");
        assertThat(adminWire).doesNotContain("event:dm.message_received");

        // 3. queue.item_assigned gửi đích danh mod1 (sẵn sàng cho P5-08)
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        sseBroadcaster.sendQueueItemAssigned(mod1Id, new QueueItemAssignedSsePayload(
                EntityType.POST.name(),
                postId,
                1,
                RiskTier.HIGH.name(),
                60.0,
                ReviewStatus.UNDER_REVIEW.name(),
                now.plusMinutes(10),
                now
        ));
        assertThat(streamBody(mod1Stream)).contains("event:queue.item_assigned");
        assertThat(streamBody(mod2Stream)).doesNotContain("event:queue.item_assigned");
        assertThat(streamBody(adminStream)).doesNotContain("event:queue.item_assigned");
        assertThat(streamBody(user1Stream)).doesNotContain("event:queue.item_assigned");

        // 4. Gọi sendHeartbeat() -> mọi kết nối sống nhận event:heartbeat
        sseBroadcaster.sendHeartbeat();
        assertThat(streamBody(user1Stream)).contains("event:heartbeat");
        assertThat(streamBody(mod1Stream)).contains("event:heartbeat");
        assertThat(streamBody(adminStream)).contains("event:heartbeat");

        // 5. Đổi vai trò qua RbacPermissionService.replaceEffectiveRole -> tự động ngắt ngay toàn bộ SSE mang vai trò cũ
        assertThat(sseBroadcaster.hasActiveConnection(mod2Id)).isTrue();
        rbacPermissionService.replaceEffectiveRole(mod2Id, Role.USER, adminId, true);
        assertThat(sseBroadcaster.hasActiveConnection(mod2Id)).isFalse();
        assertThat(sseBroadcaster.getActiveConnectionCount(mod2Id)).isZero();
    }

    @Test
    void ticketAndSseSession_rejectRoleChangeLogoutPasswordChangeAndRealExpiresAt_andDisconnectOnPasswordChange() throws Exception {
        // 1. Đổi vai trò giữa issueTicket và consumeTicket -> GET /api/v1/events/stream trả 401
        String mod2TicketBeforeRoleChange = issueSseTicket(mod2Token);
        rbacPermissionService.replaceEffectiveRole(mod2Id, Role.USER, adminId, true);
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", mod2TicketBeforeRoleChange)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        assertThat(sseBroadcaster.getActiveConnectionCount(mod2Id)).isZero();

        // 2. Logout sau khi xin ticket -> consumeTicket đối chiếu isTokenBlacklisted(sourceTokenJti) trả 401
        String user2TicketBeforeLogout = issueSseTicket(user2Token);
        mockMvc.perform(post("/api/v1/auth/logout")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user2Token)))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", user2TicketBeforeLogout)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        assertThat(sseBroadcaster.getActiveConnectionCount(user2Id)).isZero();

        // 3. Đổi mật khẩu khi thiết bị cũ đang mở SSE & còn ticket chưa tiêu thụ (cả cùng JWT lẫn khác JWT):
        //    - Kết nối SSE đang mở của thiết bị cũ bị ngắt ngay sau commit
        //    - Mọi ticket phát hành trước đổi mật khẩu đều bị chặn 401
        String deviceAToken = user1Token;
        String deviceBToken = loginAndGetToken("user1", "User1234!");

        openSseStream(deviceAToken);
        assertThat(sseBroadcaster.hasActiveConnection(user1Id)).isTrue();
        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isEqualTo(1);

        String deviceATicketBeforeChange = issueSseTicket(deviceAToken);
        String deviceBTicketBeforeChange = issueSseTicket(deviceBToken);

        mockMvc.perform(patch("/api/v1/auth/password")
                        .header(HttpHeaders.AUTHORIZATION, bearer(deviceBToken))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "currentPassword", "User1234!",
                                "newPassword", "NewUser1234!"
                        ))))
                .andExpect(status().isOk());

        // Kết nối SSE cũ trên thiết bị A bị cắt ngay lập tức sau commit đổi mật khẩu
        assertThat(sseBroadcaster.hasActiveConnection(user1Id)).isFalse();
        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isZero();

        // Cả ticket từ thiết bị A (khác jti, bị chặn bởi isUserTokenRevoked) lẫn thiết bị B (blacklisted + revoked) đều bị 401
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", deviceATicketBeforeChange)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", deviceBTicketBeforeChange)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        assertThat(sseBroadcaster.getActiveConnectionCount(user1Id)).isZero();

        // 4. Hết hạn thực sự theo expiresAt (entry vẫn tồn tại trong cache, KHÔNG mô phỏng bằng cache.evict) -> 401
        Cache ticketCache = cacheManager.getCache(CacheConfig.CACHE_SSE_TICKETS);
        assertThat(ticketCache).isNotNull();
        String expiredTicket = UUID.randomUUID().toString();
        Instant pastIssuedAt = Instant.now().minusSeconds(120);
        ticketCache.put(expiredTicket, new SseTicketService.StoredSseTicket(
                adminId,
                "admin",
                Role.ADMIN.name(),
                UUID.randomUUID().toString(),
                pastIssuedAt,
                pastIssuedAt.plusSeconds(60)
        ));
        assertThat(ticketCache.get(expiredTicket)).isNotNull();

        mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", expiredTicket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHORIZED"));
        assertThat(ticketCache.get(expiredTicket)).isNull();
        assertThat(sseBroadcaster.getActiveConnectionCount(adminId)).isZero();
    }

    @Test
    void groupChatDirectMessageModerationUpdated_excludesBidirectionalBlockedUsersEndToEnd() throws Exception {
        // Tạo thêm user3 và user4 (tất cả là USER) để lập nhóm chat 4 thành viên kiểm chứng BLOCKED 2 chiều
        String user3Token = registerAndGetToken("user3", "user3@vikids.local", "User1234!", "Người dùng 3");
        String user4Token = registerAndGetToken("user4", "user4@vikids.local", "User1234!", "Người dùng 4");
        UUID user3Id = findUserId("user3");
        UUID user4Id = findUserId("user4");

        // Đặt created_at lùi 7 ngày cho user3/user4 để tránh giới hạn rate-limit tài khoản mới
        jdbcTemplate.update(
                "UPDATE users SET created_at = ? WHERE id IN (?, ?)",
                OffsetDateTime.now(ZoneOffset.UTC).minusDays(7),
                user3Id,
                user4Id
        );
        rbacPermissionService.evictUserAuthState(user3Id);
        rbacPermissionService.evictUserAuthState(user4Id);

        // Kết bạn ACCEPTED giữa user1 với user2, user3, user4 để tạo nhóm chat GROUP 4 thành viên
        establishAcceptedFriendship(user1Id, user2Id);
        establishAcceptedFriendship(user1Id, user3Id);
        establishAcceptedFriendship(user1Id, user4Id);

        MvcResult groupConvRes = mockMvc.perform(post("/api/v1/conversations")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "type", "GROUP",
                                "name", "Nhóm kiểm thử SSE block 2 chiều",
                                "participantIds", List.of(user2Id, user3Id, user4Id)
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID groupConversationId = UUID.fromString(
                objectMapper.readTree(groupConvRes.getResponse().getContentAsString()).get("id").asText()
        );

        // Thiết lập BLOCKED 2 chiều trong nhóm chat:
        // - Chiều A chặn B: user1 chặn user3
        // - Chiều B chặn A: user4 chặn user1
        // - user2 không chặn nhau với user1
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user3Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token)))
                .andExpect(status().isOk());
        mockMvc.perform(post("/api/v1/users/{targetUserId}/block", user1Id)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user4Token)))
                .andExpect(status().isOk());

        // Mở luồng SSE cho cả 4 thành viên nhóm chat
        MvcResult user1Stream = openSseStream(user1Token);
        MvcResult user2Stream = openSseStream(user2Token);
        MvcResult user3Stream = openSseStream(user3Token);
        MvcResult user4Stream = openSseStream(user4Token);

        // user1 gửi tin nhắn ảnh vào nhóm chat GROUP -> AI chấm Visual Safety HIGH -> HELD_FOR_REVIEW + QUEUED
        UUID groupImageMediaId = insertStoredMedia(user1Id);
        MvcResult imageMsgRes = mockMvc.perform(post("/api/v1/conversations/{id}/messages", groupConversationId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user1Token))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "body", "Ảnh nhóm chat cần kiểm duyệt",
                                "mediaId", groupImageMediaId
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        UUID imageMessageId = UUID.fromString(
                objectMapper.readTree(imageMsgRes.getResponse().getContentAsString()).get("id").asText()
        );

        when(aiModerationClient.moderate(any(AiModerationPayload.class), anyBoolean()))
                .thenAnswer(inv -> {
                    AiModerationPayload payload = inv.getArgument(0);
                    return new AiAdvisoryResponse(
                            "1.0",
                            payload.requestId(),
                            payload.contentId(),
                            "clip-v1",
                            "vi-lexicon-v1",
                            0.41,
                            0.79,
                            "NSFW",
                            "HOLD",
                            "advisory",
                            null,
                            false,
                            List.of(),
                            new AiSourceScoresDto(0.05, 0.05, 0.79, 0.04),
                            List.of(),
                            List.of("nsfw_detected"),
                            "Ảnh nhóm chat mức HIGH",
                            OffsetDateTime.now(ZoneOffset.UTC).toString()
                    );
                });

        int processed = moderationWorker.pollOnceAndAwait(OffsetDateTime.now(ZoneOffset.UTC));
        assertThat(processed).isEqualTo(1);

        // user1 (tác giả) và user2 (thành viên không bị chặn) đều nhận moderation.updated với HELD_FOR_REVIEW
        awaitStreamContains(user1Stream, "event:moderation.updated");
        awaitStreamContains(user1Stream, imageMessageId.toString());
        awaitStreamContains(user2Stream, "event:moderation.updated");
        awaitStreamContains(user2Stream, imageMessageId.toString());

        assertThat(streamBody(user1Stream)).contains("\"visibilityStatus\":\"HELD_FOR_REVIEW\"");
        assertThat(streamBody(user2Stream)).contains("\"visibilityStatus\":\"HELD_FOR_REVIEW\"");

        // Bắn heartbeat để xác nhận luồng SSE của user3 & user4 vẫn sống và đã flush sạch bộ đệm
        sseBroadcaster.sendHeartbeat();
        awaitStreamContains(user3Stream, "event:heartbeat");
        awaitStreamContains(user4Stream, "event:heartbeat");

        // Cả user3 (chiều A chặn B: user1 chặn user3) lẫn user4 (chiều B chặn A: user4 chặn user1)
        // tuyệt đối KHÔNG nhận moderation.updated hay dm.message_received cho tin nhắn của user1
        String user3Wire = streamBody(user3Stream);
        String user4Wire = streamBody(user4Stream);
        assertThat(user3Wire).doesNotContain("event:moderation.updated");
        assertThat(user3Wire).doesNotContain("event:dm.message_received");
        assertThat(user3Wire).doesNotContain(imageMessageId.toString());
        assertThat(user4Wire).doesNotContain("event:moderation.updated");
        assertThat(user4Wire).doesNotContain("event:dm.message_received");
        assertThat(user4Wire).doesNotContain(imageMessageId.toString());
    }

    private String registerAndGetToken(String username, String email, String password, String displayName) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "username", username,
                                "email", email,
                                "password", password,
                                "displayName", displayName
                        ))))
                .andExpect(status().isCreated())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private String issueSseTicket(String jwtToken) throws Exception {
        MvcResult result = mockMvc.perform(post("/api/v1/events/ticket")
                        .header(HttpHeaders.AUTHORIZATION, bearer(jwtToken)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket").isNotEmpty())
                .andExpect(jsonPath("$.expiresInSeconds").value(60))
                .andReturn();
        JsonNode json = objectMapper.readTree(result.getResponse().getContentAsString());
        return json.get("ticket").asText();
    }

    private MvcResult openSseStream(String jwtToken) throws Exception {
        String ticket = issueSseTicket(jwtToken);
        return mockMvc.perform(get("/api/v1/events/stream")
                        .param("ticket", ticket)
                        .accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isOk())
                .andExpect(request().asyncStarted())
                .andReturn();
    }

    private String streamBody(MvcResult mvcResult) {
        return new String(mvcResult.getResponse().getContentAsByteArray(), StandardCharsets.UTF_8);
    }

    private void awaitStreamContains(MvcResult mvcResult, String expectedSubstring) throws InterruptedException {
        long deadline = System.nanoTime() + 3_000_000_000L;
        while (System.nanoTime() < deadline) {
            if (streamBody(mvcResult).contains(expectedSubstring)) {
                return;
            }
            Thread.sleep(20);
        }
        assertThat(streamBody(mvcResult)).contains(expectedSubstring);
    }

    private void establishAcceptedFriendship(UUID a, UUID b) {
        FriendshipId pair = FriendshipId.of(a, b);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        jdbcTemplate.update(
                """
                INSERT INTO friendships (user_low_id, user_high_id, requester_id, status, created_at, updated_at)
                VALUES (?, ?, ?, 'ACCEPTED', ?, ?)
                """,
                pair.getUserLowId(),
                pair.getUserHighId(),
                a,
                now,
                now
        );
    }

    private UUID insertStoredMedia(UUID uploaderId) {
        UUID mediaId = UUID.randomUUID();
        byte[] content = ("fake-image-bytes-" + mediaId).getBytes(StandardCharsets.UTF_8);
        String storagePath = mediaStorageService.store(mediaId, "jpg", content);
        storedMediaPaths.add(storagePath);
        MediaFileEntity entity = new MediaFileEntity(
                mediaId,
                uploaderId,
                storagePath,
                "image/jpeg",
                content.length,
                "a".repeat(64),
                OffsetDateTime.now(ZoneOffset.UTC)
        );
        mediaFileRepository.saveAndFlush(entity);
        return mediaId;
    }

    private UUID findUserId(String username) {
        return userRepository.findByUsernameIgnoreCase(username).orElseThrow().getId();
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
        return objectMapper.readTree(result.getResponse().getContentAsString()).get("accessToken").asText();
    }

    private String bearer(String token) {
        return "Bearer " + token;
    }

    private void cleanDatabase() {
        jdbcTemplate.execute("DELETE FROM audit_logs");
        jdbcTemplate.execute("DELETE FROM moderation_claims");
        jdbcTemplate.execute("DELETE FROM moderation_decisions");
        jdbcTemplate.execute("DELETE FROM ai_analyses");
        jdbcTemplate.execute("DELETE FROM moderation_jobs");
        jdbcTemplate.execute("DELETE FROM appeals");
        jdbcTemplate.execute("DELETE FROM reports");
        jdbcTemplate.execute("DELETE FROM direct_messages");
        jdbcTemplate.execute("DELETE FROM conversation_participants");
        jdbcTemplate.execute("DELETE FROM conversations");
        jdbcTemplate.execute("DELETE FROM comment_likes");
        jdbcTemplate.execute("DELETE FROM comments");
        jdbcTemplate.execute("DELETE FROM post_likes");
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
