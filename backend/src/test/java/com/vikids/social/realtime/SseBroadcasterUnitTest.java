package com.vikids.social.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.service.RbacPermissionService;
import com.vikids.social.auth.service.RbacPermissionService.UserAuthSnapshot;
import com.vikids.social.auth.service.TokenBlacklistService;
import com.vikids.social.chat.dto.ChatDtos.DmMessageReceivedSsePayload;
import com.vikids.social.chat.repository.ConversationParticipantRepository;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.ReviewStatus;
import com.vikids.social.common.enums.RiskTier;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.enums.VisibilityStatus;
import com.vikids.social.common.exception.TooManyRequestsException;
import com.vikids.social.common.exception.UnauthorizedException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationUpdatedEvent;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationUpdatedSsePayload;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedEvent;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedSsePayload;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.realtime.SseDtos.AdminSystemStatsSummarySsePayload;
import com.vikids.social.realtime.SseDtos.HeartbeatSsePayload;
import com.vikids.social.realtime.SseDtos.QueueItemAssignedSsePayload;
import com.vikids.social.realtime.SseDtos.SseAuthenticatedPrincipal;
import com.vikids.social.realtime.SseDtos.SseTicketResponse;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.concurrent.ConcurrentMapCacheManager;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyEmitter;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SseBroadcasterUnitTest {

    private record RecordedSseEvent(String eventName, Object data) {}

    // SseEmitter kiểm thử ghi lại chính xác tên sự kiện & payload mà không lệ thuộc Servlet async
    private static final class RecordingSseEmitter extends SseEmitter {
        private final List<RecordedSseEvent> events = new CopyOnWriteArrayList<>();
        private final AtomicBoolean completed = new AtomicBoolean(false);
        private final AtomicBoolean failNextSendWithIo = new AtomicBoolean(false);
        private Runnable completionCallback;
        private Runnable timeoutCallback;
        private Consumer<Throwable> errorCallback;

        RecordingSseEmitter(long timeoutMs) {
            super(timeoutMs);
        }

        @Override
        public void send(SseEventBuilder builder) throws IOException {
            if (failNextSendWithIo.get()) {
                throw new IOException("Simulated broken pipe");
            }
            String eventName = null;
            Object data = null;
            for (ResponseBodyEmitter.DataWithMediaType part : builder.build()) {
                Object value = part.getData();
                if (value instanceof String str) {
                    for (String line : str.split("\n")) {
                        if (line.startsWith("event:")) {
                            eventName = line.substring("event:".length()).trim();
                        }
                    }
                } else if (value != null) {
                    data = value;
                }
            }
            events.add(new RecordedSseEvent(eventName, data));
        }

        @Override
        public void onCompletion(Runnable callback) {
            this.completionCallback = callback;
        }

        @Override
        public void onTimeout(Runnable callback) {
            this.timeoutCallback = callback;
        }

        @Override
        public void onError(Consumer<Throwable> callback) {
            this.errorCallback = callback;
        }

        @Override
        public void complete() {
            if (completed.compareAndSet(false, true) && completionCallback != null) {
                completionCallback.run();
            }
        }

        void simulateClientCompletion() {
            if (completionCallback != null) {
                completionCallback.run();
            }
        }

        void simulateTimeout() {
            if (timeoutCallback != null) {
                timeoutCallback.run();
            }
        }

        void simulateError(Throwable ex) {
            if (errorCallback != null) {
                errorCallback.accept(ex);
            }
        }

        void failSendsWithIoException() {
            failNextSendWithIo.set(true);
        }

        boolean isCompleted() {
            return completed.get();
        }

        List<RecordedSseEvent> events() {
            return List.copyOf(events);
        }

        List<RecordedSseEvent> eventsNamed(String name) {
            return events.stream().filter(e -> name.equals(e.eventName())).toList();
        }
    }

    private static final class TestableSseBroadcaster extends SseBroadcaster {
        private final List<RecordingSseEmitter> createdEmitters = new CopyOnWriteArrayList<>();

        TestableSseBroadcaster(
                ViKidsProperties properties,
                ConversationParticipantRepository participantRepository,
                PostCacheService postCacheService
        ) {
            super(properties, participantRepository, postCacheService);
        }

        @Override
        protected SseEmitter createEmitter(long timeoutMs) {
            RecordingSseEmitter emitter = new RecordingSseEmitter(timeoutMs);
            createdEmitters.add(emitter);
            return emitter;
        }

        RecordingSseEmitter connectRecording(UUID userId, String username, Role role) {
            return (RecordingSseEmitter) connect(new SseAuthenticatedPrincipal(userId, username, role.name()));
        }
    }

    private ConversationParticipantRepository conversationParticipantRepository;
    private PostCacheService postCacheService;
    private TestableSseBroadcaster broadcaster;
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        conversationParticipantRepository = mock(ConversationParticipantRepository.class);
        postCacheService = mock(PostCacheService.class);
        broadcaster = new TestableSseBroadcaster(
                testProperties(true, 60L, 5),
                conversationParticipantRepository,
                postCacheService
        );
        objectMapper = new ObjectMapper()
                .registerModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    @Test
    void connect_enforcesMaxFiveConnectionsPerUser_andReclaimsSlotOnLifecycleCallbacks() {
        UUID userId = UUID.randomUUID();
        List<RecordingSseEmitter> emitters = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            RecordingSseEmitter emitter = broadcaster.connectRecording(userId, "user1", Role.USER);
            emitters.add(emitter);
            assertThat(emitter.eventsNamed(SseBroadcaster.EVENT_CONNECTED)).hasSize(1);
        }

        assertThat(broadcaster.getActiveConnectionCount(userId)).isEqualTo(5);
        assertThat(broadcaster.hasActiveConnection(userId)).isTrue();
        assertThat(broadcaster.getLastDisconnectedAt(userId)).isEmpty();

        // Kết nối thứ 6 phải bị chặn cứng 429 TOO_MANY_REQUESTS kèm Retry-After > 0
        assertThatThrownBy(() -> broadcaster.connectRecording(userId, "user1", Role.USER))
                .isInstanceOf(TooManyRequestsException.class)
                .satisfies(ex -> assertThat(((TooManyRequestsException) ex).getRetryAfterSeconds()).isGreaterThan(0L));
        assertThat(broadcaster.getActiveConnectionCount(userId)).isEqualTo(5);

        // Đóng 1 kết nối qua onCompletion -> giảm còn 4 và mở mới lại thành công
        emitters.get(0).simulateClientCompletion();
        assertThat(broadcaster.getActiveConnectionCount(userId)).isEqualTo(4);
        RecordingSseEmitter sixth = broadcaster.connectRecording(userId, "user1", Role.USER);
        assertThat(broadcaster.getActiveConnectionCount(userId)).isEqualTo(5);

        // Xác nhận onTimeout và onError đều dọn kết nối idempotent, không rò rỉ bộ nhớ
        emitters.get(1).simulateTimeout();
        emitters.get(1).simulateTimeout();
        emitters.get(2).simulateError(new IOException("reset"));
        emitters.get(3).simulateClientCompletion();
        emitters.get(4).simulateClientCompletion();
        sixth.simulateClientCompletion();

        assertThat(broadcaster.getActiveConnectionCount(userId)).isZero();
        assertThat(broadcaster.hasActiveConnection(userId)).isFalse();
        assertThat(broadcaster.getLastDisconnectedAt(userId)).isPresent();
    }

    @Test
    void roleIsolation_routesEventsStrictlyByIndependentRole() {
        UUID user1Id = UUID.randomUUID();
        UUID user2Id = UUID.randomUUID();
        UUID blockedUserId = UUID.randomUUID();
        UUID mod1Id = UUID.randomUUID();
        UUID mod2Id = UUID.randomUUID();
        UUID adminId = UUID.randomUUID();
        UUID convId = UUID.randomUUID();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        RecordingSseEmitter user1Emitter = broadcaster.connectRecording(user1Id, "user1", Role.USER);
        RecordingSseEmitter user2Emitter = broadcaster.connectRecording(user2Id, "user2", Role.USER);
        RecordingSseEmitter blockedUserEmitter = broadcaster.connectRecording(blockedUserId, "user3", Role.USER);
        RecordingSseEmitter mod1Emitter = broadcaster.connectRecording(mod1Id, "mod1", Role.MODERATOR);
        RecordingSseEmitter mod2Emitter = broadcaster.connectRecording(mod2Id, "mod2", Role.MODERATOR);
        RecordingSseEmitter adminEmitter = broadcaster.connectRecording(adminId, "admin", Role.ADMIN);

        // 1. dm.message_received: chỉ gửi cho eligibleRecipientIds có role USER (không gửi sender, blocked, MOD, ADMIN)
        DmMessageReceivedSsePayload dmPayload = new DmMessageReceivedSsePayload(
                UUID.randomUUID(),
                convId,
                new UserSummaryDto(user1Id, "user1", "User 1", null),
                "Chào bạn nhé",
                null,
                VisibilityStatus.PUBLISHED.name(),
                now
        );
        broadcaster.fanOutMessageReceived(List.of(user2Id, mod1Id, adminId), dmPayload);

        assertThat(user2Emitter.eventsNamed(SseBroadcaster.EVENT_DM_MESSAGE_RECEIVED)).hasSize(1);
        assertThat(user1Emitter.eventsNamed(SseBroadcaster.EVENT_DM_MESSAGE_RECEIVED)).isEmpty();
        assertThat(blockedUserEmitter.eventsNamed(SseBroadcaster.EVENT_DM_MESSAGE_RECEIVED)).isEmpty();
        assertThat(mod1Emitter.eventsNamed(SseBroadcaster.EVENT_DM_MESSAGE_RECEIVED)).isEmpty();
        assertThat(adminEmitter.eventsNamed(SseBroadcaster.EVENT_DM_MESSAGE_RECEIVED)).isEmpty();

        // 2. moderation.updated cho POST: chỉ gửi tác giả (USER), không gửi user khác / MOD / ADMIN
        UUID postId = UUID.randomUUID();
        ModerationUpdatedSsePayload postModPayload = new ModerationUpdatedSsePayload(
                EntityType.POST.name(),
                postId,
                null,
                1,
                VisibilityStatus.HELD_FOR_REVIEW.name(),
                ReviewStatus.QUEUED.name(),
                RiskTier.HIGH.name(),
                now
        );
        broadcaster.onModerationUpdated(new ModerationUpdatedEvent(user1Id, null, postModPayload));

        assertThat(user1Emitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED))
                .extracting(e -> ((ModerationUpdatedSsePayload) e.data()).entityId())
                .containsExactly(postId);
        assertThat(user2Emitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED)).isEmpty();
        assertThat(mod1Emitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED)).isEmpty();
        assertThat(adminEmitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED)).isEmpty();

        // 3. moderation.updated cho DIRECT_MESSAGE: gửi cho thành viên hội thoại (USER) trừ người BLOCKED 2 chiều với owner
        UUID dmId = UUID.randomUUID();
        when(conversationParticipantRepository.findUserIdsByConversationId(convId))
                .thenReturn(List.of(user1Id, user2Id, blockedUserId, mod1Id, adminId));
        when(postCacheService.getBlockedUserIds(user1Id))
                .thenReturn(Set.of(blockedUserId));

        ModerationUpdatedSsePayload dmModPayload = new ModerationUpdatedSsePayload(
                EntityType.DIRECT_MESSAGE.name(),
                dmId,
                convId,
                1,
                VisibilityStatus.HELD_FOR_REVIEW.name(),
                ReviewStatus.QUEUED.name(),
                RiskTier.HIGH.name(),
                now
        );
        broadcaster.onModerationUpdated(new ModerationUpdatedEvent(user1Id, convId, dmModPayload));

        assertThat(user1Emitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED))
                .extracting(e -> ((ModerationUpdatedSsePayload) e.data()).entityId())
                .containsExactly(postId, dmId);
        assertThat(user2Emitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED))
                .extracting(e -> ((ModerationUpdatedSsePayload) e.data()).entityId())
                .containsExactly(dmId);
        assertThat(blockedUserEmitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED)).isEmpty();
        assertThat(mod1Emitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED)).isEmpty();
        assertThat(adminEmitter.eventsNamed(SseBroadcaster.EVENT_MODERATION_UPDATED)).isEmpty();

        // 4. queue.item_updated: MODERATOR nhận đủ payload; ADMIN chỉ nhận bản tóm tắt chỉ số không có entityId/priorityScore/claimedByReviewerId; USER không nhận
        QueueItemUpdatedSsePayload queuePayload = new QueueItemUpdatedSsePayload(
                EntityType.POST.name(),
                postId,
                ReviewStatus.QUEUED.name(),
                RiskTier.HIGH.name(),
                128.5,
                mod1Id,
                now
        );
        broadcaster.onQueueItemUpdated(new QueueItemUpdatedEvent(queuePayload));

        assertThat(user1Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_UPDATED)).isEmpty();
        assertThat(user2Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_UPDATED)).isEmpty();
        assertThat(mod1Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_UPDATED)).hasSize(1);
        assertThat(mod2Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_UPDATED)).hasSize(1);
        QueueItemUpdatedSsePayload receivedByMod =
                (QueueItemUpdatedSsePayload) mod1Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_UPDATED).getFirst().data();
        assertThat(receivedByMod.entityId()).isEqualTo(postId);
        assertThat(receivedByMod.priorityScore()).isEqualTo(128.5);
        assertThat(receivedByMod.claimedByReviewerId()).isEqualTo(mod1Id);

        assertThat(adminEmitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_UPDATED)).hasSize(1);
        Object rawAdminData = adminEmitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_UPDATED).getFirst().data();
        assertThat(rawAdminData).isInstanceOf(AdminSystemStatsSummarySsePayload.class);
        JsonNode adminJson = objectMapper.valueToTree(rawAdminData);
        assertThat(adminJson.get("entityType").asText()).isEqualTo(EntityType.POST.name());
        assertThat(adminJson.get("reviewStatus").asText()).isEqualTo(ReviewStatus.QUEUED.name());
        assertThat(adminJson.get("riskTier").asText()).isEqualTo(RiskTier.HIGH.name());
        assertThat(adminJson.has("updatedAt")).isTrue();
        assertThat(adminJson.has("entityId")).isFalse();
        assertThat(adminJson.has("priorityScore")).isFalse();
        assertThat(adminJson.has("claimedByReviewerId")).isFalse();

        // 5. queue.item_assigned: CHỈ đích danh mod1 (MODERATOR); tuyệt đối không gửi mod2, USER hay ADMIN
        QueueItemAssignedSsePayload assignedPayload = new QueueItemAssignedSsePayload(
                EntityType.POST.name(),
                postId,
                1,
                RiskTier.HIGH.name(),
                128.5,
                ReviewStatus.UNDER_REVIEW.name(),
                now.plusMinutes(10),
                now
        );
        broadcaster.sendQueueItemAssigned(mod1Id, assignedPayload);
        broadcaster.sendQueueItemAssigned(adminId, assignedPayload);
        broadcaster.sendQueueItemAssigned(user1Id, assignedPayload);

        assertThat(mod1Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_ASSIGNED)).hasSize(1);
        assertThat(mod2Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_ASSIGNED)).isEmpty();
        assertThat(adminEmitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_ASSIGNED)).isEmpty();
        assertThat(user1Emitter.eventsNamed(SseBroadcaster.EVENT_QUEUE_ITEM_ASSIGNED)).isEmpty();
    }

    @Test
    void heartbeat_sendsToLiveConnections_andEvictsBrokenIoConnections() {
        UUID healthyUserId = UUID.randomUUID();
        UUID brokenUserId = UUID.randomUUID();

        RecordingSseEmitter healthyEmitter = broadcaster.connectRecording(healthyUserId, "user1", Role.USER);
        RecordingSseEmitter brokenEmitter = broadcaster.connectRecording(brokenUserId, "user2", Role.USER);
        brokenEmitter.failSendsWithIoException();

        broadcaster.sendHeartbeat();

        assertThat(healthyEmitter.eventsNamed(SseBroadcaster.EVENT_HEARTBEAT)).hasSize(1);
        HeartbeatSsePayload hb = (HeartbeatSsePayload) healthyEmitter
                .eventsNamed(SseBroadcaster.EVENT_HEARTBEAT)
                .getFirst()
                .data();
        assertThat(hb.timestamp()).isNotNull();

        assertThat(broadcaster.getActiveConnectionCount(healthyUserId)).isEqualTo(1);
        assertThat(broadcaster.getActiveConnectionCount(brokenUserId)).isZero();
        assertThat(broadcaster.hasActiveConnection(brokenUserId)).isFalse();
        assertThat(brokenEmitter.isCompleted()).isTrue();
        assertThat(broadcaster.getLastDisconnectedAt(brokenUserId)).isPresent();
    }

    @Test
    void scheduledHeartbeat_respectsHeartbeatEnabledFlag() {
        TestableSseBroadcaster disabledBroadcaster = new TestableSseBroadcaster(
                testProperties(false, 60L, 5),
                conversationParticipantRepository,
                postCacheService
        );
        UUID userId = UUID.randomUUID();
        RecordingSseEmitter emitter = disabledBroadcaster.connectRecording(userId, "user1", Role.USER);

        disabledBroadcaster.scheduledHeartbeat();
        assertThat(emitter.eventsNamed(SseBroadcaster.EVENT_HEARTBEAT)).isEmpty();

        disabledBroadcaster.sendHeartbeat();
        assertThat(emitter.eventsNamed(SseBroadcaster.EVENT_HEARTBEAT)).hasSize(1);
    }

    @Test
    void disconnectUser_closesAllConnectionsImmediatelyWithoutAffectingOtherUsers() {
        UUID user1Id = UUID.randomUUID();
        UUID user2Id = UUID.randomUUID();

        RecordingSseEmitter u1Conn1 = broadcaster.connectRecording(user1Id, "user1", Role.USER);
        RecordingSseEmitter u1Conn2 = broadcaster.connectRecording(user1Id, "user1", Role.USER);
        RecordingSseEmitter u1Conn3 = broadcaster.connectRecording(user1Id, "user1", Role.USER);
        RecordingSseEmitter u2Conn = broadcaster.connectRecording(user2Id, "user2", Role.USER);

        int closed = broadcaster.disconnectUser(user1Id);

        assertThat(closed).isEqualTo(3);
        assertThat(u1Conn1.isCompleted()).isTrue();
        assertThat(u1Conn2.isCompleted()).isTrue();
        assertThat(u1Conn3.isCompleted()).isTrue();
        assertThat(broadcaster.getActiveConnectionCount(user1Id)).isZero();
        assertThat(broadcaster.hasActiveConnection(user1Id)).isFalse();
        assertThat(broadcaster.getLastDisconnectedAt(user1Id)).isPresent();

        assertThat(u2Conn.isCompleted()).isFalse();
        assertThat(broadcaster.getActiveConnectionCount(user2Id)).isEqualTo(1);
        assertThat(broadcaster.hasActiveConnection(user2Id)).isTrue();
    }

    @Test
    void connect_enforcesMaxFiveConnectionsAtomicallyUnderConcurrency() throws Exception {
        UUID userId = UUID.randomUUID();
        int threads = 10;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger rateLimited = new AtomicInteger(0);

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        broadcaster.connectRecording(userId, "user1", Role.USER);
                        successes.incrementAndGet();
                    } catch (TooManyRequestsException ex) {
                        assertThat(ex.getRetryAfterSeconds()).isGreaterThan(0L);
                        rateLimited.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(successes.get()).isEqualTo(5);
        assertThat(rateLimited.get()).isEqualTo(5);
        assertThat(broadcaster.getActiveConnectionCount(userId)).isEqualTo(5);
    }

    @Test
    void onModerationUpdated_directMessage_shortCircuitsWhenNoClientsOnline() {
        UUID convId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        ModerationUpdatedSsePayload dmModPayload = new ModerationUpdatedSsePayload(
                EntityType.DIRECT_MESSAGE.name(),
                UUID.randomUUID(),
                convId,
                1,
                VisibilityStatus.HELD_FOR_REVIEW.name(),
                ReviewStatus.QUEUED.name(),
                RiskTier.HIGH.name(),
                OffsetDateTime.now(ZoneOffset.UTC)
        );

        broadcaster.onModerationUpdated(new ModerationUpdatedEvent(ownerId, convId, dmModPayload));

        verifyNoInteractions(conversationParticipantRepository, postCacheService);
    }

    @Test
    void ticketService_consumesTicketAtomicallyUnderConcurrency_andRejectsSuspendedOrExpired() throws Exception {
        ViKidsProperties props = testProperties(false, 60L, 5);
        SimpleCacheManager cacheManager = (SimpleCacheManager) new CacheConfig().cacheManager(props);
        cacheManager.afterPropertiesSet();
        RbacPermissionService rbac = mock(RbacPermissionService.class);
        TokenBlacklistService tokenBlacklistService = new TokenBlacklistService(cacheManager);
        SseTicketService ticketService = new SseTicketService(cacheManager, rbac, tokenBlacklistService, props);

        UUID userId = UUID.randomUUID();
        OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC).minusDays(2);
        UserAuthSnapshot activeSnapshot = new UserAuthSnapshot(
                userId,
                "user1",
                UserStatus.ACTIVE.name(),
                Role.USER.name(),
                createdAt
        );
        when(rbac.getUserAuthSnapshot(userId)).thenReturn(activeSnapshot);
        when(rbac.getPermissionsForRole(Role.USER.name())).thenReturn(Set.of("AUTH:READ"));

        AuthenticatedUser principal = new AuthenticatedUser(
                userId,
                "user1",
                Role.USER.name(),
                UserStatus.ACTIVE.name(),
                createdAt,
                UUID.randomUUID().toString(),
                Instant.now().plusSeconds(3600)
        );
        SseTicketResponse issued = ticketService.issueTicket(principal);
        assertThat(issued.expiresInSeconds()).isEqualTo(60L);
        assertThat(UUID.fromString(issued.ticket())).isNotNull();

        // 8 luồng cùng tiêu thụ đúng 1 ticket -> duy nhất 1 luồng thành công, 7 luồng còn lại nhận 401
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger unauthorized = new AtomicInteger(0);

        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        ticketService.consumeTicket(issued.ticket());
                        successes.incrementAndGet();
                    } catch (UnauthorizedException ex) {
                        unauthorized.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(successes.get()).isEqualTo(1);
        assertThat(unauthorized.get()).isEqualTo(threads - 1);

        // User bị chuyển SUSPENDED sau khi xin ticket -> consumeTicket fail-closed 401
        SseTicketResponse suspendedTicket = ticketService.issueTicket(principal);
        when(rbac.getUserAuthSnapshot(userId)).thenReturn(new UserAuthSnapshot(
                userId,
                "user1",
                UserStatus.SUSPENDED.name(),
                Role.USER.name(),
                createdAt
        ));
        assertThatThrownBy(() -> ticketService.consumeTicket(suspendedTicket.ticket()))
                .isInstanceOf(UnauthorizedException.class);
    }

    @Test
    void ticketService_enforcesRealExpiresAt_blacklistRevocationRoleChange_andAtomicConcurrentMapOrFailClosed() throws Exception {
        ViKidsProperties props = testProperties(false, 60L, 5);
        SimpleCacheManager cacheManager = (SimpleCacheManager) new CacheConfig().cacheManager(props);
        cacheManager.afterPropertiesSet();
        RbacPermissionService rbac = mock(RbacPermissionService.class);
        TokenBlacklistService tokenBlacklistService = new TokenBlacklistService(cacheManager);

        AtomicReference<Instant> clockInstant = new AtomicReference<>(Instant.parse("2026-12-31T10:00:00Z"));
        Clock mutableClock = new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return clockInstant.get();
            }
        };

        SseTicketService ticketService = new SseTicketService(
                cacheManager,
                rbac,
                tokenBlacklistService,
                props,
                mutableClock
        );

        UUID userId = UUID.randomUUID();
        OffsetDateTime createdAt = OffsetDateTime.now(ZoneOffset.UTC).minusDays(3);
        when(rbac.getUserAuthSnapshot(userId)).thenReturn(new UserAuthSnapshot(
                userId,
                "user1",
                UserStatus.ACTIVE.name(),
                Role.USER.name(),
                createdAt
        ));
        when(rbac.getPermissionsForRole(Role.USER.name())).thenReturn(Set.of("AUTH:READ"));
        when(rbac.getPermissionsForRole(Role.MODERATOR.name())).thenReturn(Set.of("AUTH:READ"));

        String jti1 = UUID.randomUUID().toString();
        AuthenticatedUser principal1 = new AuthenticatedUser(
                userId,
                "user1",
                Role.USER.name(),
                UserStatus.ACTIVE.name(),
                createdAt,
                jti1,
                Instant.now().plusSeconds(3600)
        );

        // 1. Hết hạn thực sự theo expiresAt (bản ghi vẫn nằm trong Caffeine cache, KHÔNG evict) -> 401
        SseTicketResponse expiringTicket = ticketService.issueTicket(principal1);
        Cache sseCache = cacheManager.getCache(CacheConfig.CACHE_SSE_TICKETS);
        assertThat(sseCache).isNotNull();
        assertThat(sseCache.get(expiringTicket.ticket())).isNotNull();

        clockInstant.set(clockInstant.get().plusSeconds(60));
        assertThatThrownBy(() -> ticketService.consumeTicket(expiringTicket.ticket()))
                .isInstanceOf(UnauthorizedException.class);
        assertThat(sseCache.get(expiringTicket.ticket())).isNull();

        // 2. JWT nguồn bị logout (blacklistToken) sau khi xin ticket -> 401
        SseTicketResponse loggedOutTicket = ticketService.issueTicket(principal1);
        tokenBlacklistService.blacklistToken(jti1, Instant.now().plusSeconds(3600));
        assertThatThrownBy(() -> ticketService.consumeTicket(loggedOutTicket.ticket()))
                .isInstanceOf(UnauthorizedException.class);

        // 3. User đổi mật khẩu / thu hồi toàn bộ phiên cũ sau khi xin ticket (JWT khác jti) -> 401
        String jti2 = UUID.randomUUID().toString();
        AuthenticatedUser principal2 = new AuthenticatedUser(
                userId,
                "user1",
                Role.USER.name(),
                UserStatus.ACTIVE.name(),
                createdAt,
                jti2,
                Instant.now().plusSeconds(3600)
        );
        SseTicketResponse revokedByCutoffTicket = ticketService.issueTicket(principal2);
        tokenBlacklistService.revokeAllUserTokensBefore(userId, clockInstant.get().plusSeconds(1));
        assertThatThrownBy(() -> ticketService.consumeTicket(revokedByCutoffTicket.ticket()))
                .isInstanceOf(UnauthorizedException.class);

        // 4. Đổi vai trò giữa issueTicket và consumeTicket (kể cả khi chưa đặt cutoff) -> 401
        Cache revocationCache = cacheManager.getCache(CacheConfig.CACHE_USER_TOKEN_REVOCATION);
        if (revocationCache != null) {
            revocationCache.clear();
        }
        SseTicketResponse roleChangedTicket = ticketService.issueTicket(principal2);
        when(rbac.getUserAuthSnapshot(userId)).thenReturn(new UserAuthSnapshot(
                userId,
                "user1",
                UserStatus.ACTIVE.name(),
                Role.MODERATOR.name(),
                createdAt
        ));
        assertThatThrownBy(() -> ticketService.consumeTicket(roleChangedTicket.ticket()))
                .isInstanceOf(UnauthorizedException.class);

        // 5. ConcurrentMapCache tiêu thụ ticket nguyên tử dưới 8 luồng đồng thời (không rơi về get + evict)
        when(rbac.getUserAuthSnapshot(userId)).thenReturn(new UserAuthSnapshot(
                userId,
                "user1",
                UserStatus.ACTIVE.name(),
                Role.USER.name(),
                createdAt
        ));
        ConcurrentMapCacheManager concurrentMapCacheManager = new ConcurrentMapCacheManager(
                CacheConfig.CACHE_SSE_TICKETS,
                CacheConfig.CACHE_JWT_BLACKLIST,
                CacheConfig.CACHE_USER_TOKEN_REVOCATION
        );
        TokenBlacklistService concurrentMapBlacklist = new TokenBlacklistService(concurrentMapCacheManager);
        SseTicketService concurrentMapTicketService = new SseTicketService(
                concurrentMapCacheManager,
                rbac,
                concurrentMapBlacklist,
                props
        );
        SseTicketResponse cmTicket = concurrentMapTicketService.issueTicket(principal2);
        int threads = 8;
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threads);
        AtomicInteger successes = new AtomicInteger(0);
        AtomicInteger unauthorized = new AtomicInteger(0);
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                pool.submit(() -> {
                    ready.countDown();
                    try {
                        start.await(5, TimeUnit.SECONDS);
                        concurrentMapTicketService.consumeTicket(cmTicket.ticket());
                        successes.incrementAndGet();
                    } catch (UnauthorizedException ex) {
                        unauthorized.incrementAndGet();
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
        }
        assertThat(successes.get()).isEqualTo(1);
        assertThat(unauthorized.get()).isEqualTo(threads - 1);

        // 6. Backend cache không hỗ trợ remove nguyên tử (vd RedisCache trước P8) fail-closed thay vì rơi âm thầm xuống get + evict
        CacheManager unsupportedCacheManager = mock(CacheManager.class);
        Cache unsupportedCache = mock(Cache.class);
        when(unsupportedCacheManager.getCache(CacheConfig.CACHE_SSE_TICKETS)).thenReturn(unsupportedCache);
        when(unsupportedCache.getName()).thenReturn(CacheConfig.CACHE_SSE_TICKETS);
        when(unsupportedCache.getNativeCache()).thenReturn(new Object());
        SseTicketService unsupportedBackendService = new SseTicketService(
                unsupportedCacheManager,
                rbac,
                tokenBlacklistService,
                props
        );
        assertThatThrownBy(() -> unsupportedBackendService.consumeTicket(UUID.randomUUID().toString()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("TODO(P8)");
    }

    private static ViKidsProperties testProperties(boolean heartbeatEnabled, long ticketTtlSeconds, int maxConn) {
        return new ViKidsProperties(
                new ViKidsProperties.Cors(List.of("http://localhost:3000")),
                new ViKidsProperties.Ai("http://127.0.0.1:8000", "test-token", 3000, 15000),
                new ViKidsProperties.Worker(false, 1000L, 5, 90, 30000L, 3, 3, 60),
                new ViKidsProperties.Jwt("test-secret-at-least-32-bytes-long", 86400),
                new ViKidsProperties.Security(5, 15),
                new ViKidsProperties.RateLimit(true, 5, 3),
                new ViKidsProperties.ProfanityMask(true),
                new ViKidsProperties.Media("../storage/uploads", 20_971_520L, 5_242_880L, 12_000, 50_000_000L, 24, "0 0 3 * * *"),
                new ViKidsProperties.Policy(false, 300_000L, 200),
                new ViKidsProperties.Sse(ticketTtlSeconds, maxConn, 25_000L, heartbeatEnabled, 1_800_000L)
        );
    }
}
