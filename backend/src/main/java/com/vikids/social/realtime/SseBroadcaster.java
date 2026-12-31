package com.vikids.social.realtime;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.vikids.social.chat.dto.ChatDtos.DmMessageReceivedSsePayload;
import com.vikids.social.chat.repository.ConversationParticipantRepository;
import com.vikids.social.chat.service.ChatRealtimeDispatcher.ChatMessageFanOutSink;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.exception.TooManyRequestsException;
import com.vikids.social.config.ViKidsProperties;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationRealtimeSink;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.ModerationUpdatedEvent;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedEvent;
import com.vikids.social.moderation.service.ModerationRealtimeEventPublisher.QueueItemUpdatedSsePayload;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.realtime.SseDtos.AdminSystemStatsSummarySsePayload;
import com.vikids.social.realtime.SseDtos.ConnectedSsePayload;
import com.vikids.social.realtime.SseDtos.HeartbeatSsePayload;
import com.vikids.social.realtime.SseDtos.QueueItemAssignedSsePayload;
import com.vikids.social.realtime.SseDtos.SseAuthenticatedPrincipal;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

// Quản lý toàn bộ kết nối SSE đang mở theo userId & roleCode với lọc sự kiện tách biệt 3 vai trò (RULE-S01),
// giới hạn cứng tối đa 5 kết nối/user (429 + Retry-After), heartbeat 25s và đóng kết nối tức thì khi SUSPENDED/đổi role (RULE-S04)
@Component
public class SseBroadcaster implements ChatMessageFanOutSink, ModerationRealtimeSink {

    private static final Logger log = LoggerFactory.getLogger(SseBroadcaster.class);

    public static final String EVENT_CONNECTED = "connected";
    public static final String EVENT_HEARTBEAT = "heartbeat";
    public static final String EVENT_MODERATION_UPDATED = "moderation.updated";
    public static final String EVENT_QUEUE_ITEM_UPDATED = "queue.item_updated";
    public static final String EVENT_QUEUE_ITEM_ASSIGNED = "queue.item_assigned";
    public static final String EVENT_DM_MESSAGE_RECEIVED = "dm.message_received";

    private static final long MAX_CONNECTIONS_RETRY_AFTER_SECONDS = 30L;
    private static final long LAST_DISCONNECTED_MAX_SIZE = 5_000L;
    private static final Duration LAST_DISCONNECTED_TTL = Duration.ofHours(1);

    static final class SseClientConnection {
        private final String connectionId;
        private final UUID userId;
        private final String roleCode;
        private final SseEmitter emitter;
        private final Instant connectedAt;
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private final ReentrantLock sendLock = new ReentrantLock();

        SseClientConnection(UUID userId, String roleCode, SseEmitter emitter, Instant connectedAt) {
            this.connectionId = UUID.randomUUID().toString();
            this.userId = userId;
            this.roleCode = roleCode;
            this.emitter = emitter;
            this.connectedAt = connectedAt;
        }

        String connectionId() {
            return connectionId;
        }

        UUID userId() {
            return userId;
        }

        String roleCode() {
            return roleCode;
        }

        SseEmitter emitter() {
            return emitter;
        }

        Instant connectedAt() {
            return connectedAt;
        }

        AtomicBoolean closed() {
            return closed;
        }

        ReentrantLock sendLock() {
            return sendLock;
        }
    }

    private final ConcurrentHashMap<UUID, CopyOnWriteArrayList<SseClientConnection>> connectionsByUser =
            new ConcurrentHashMap<>();
    // Lưu mốc ngắt kết nối cuối cùng trên Caffeine cache có giới hạn kích thước (5.000) & TTL 1 giờ
    // chống rò rỉ bộ nhớ cho USER/ADMIN (sẵn sàng cho P5-08 phát hiện Mod rớt SSE > 2–3 phút)
    private final com.github.benmanes.caffeine.cache.Cache<UUID, Instant> lastDisconnectedAtByUser =
            Caffeine.newBuilder()
                    .maximumSize(LAST_DISCONNECTED_MAX_SIZE)
                    .expireAfterWrite(LAST_DISCONNECTED_TTL)
                    .build();

    private final ViKidsProperties properties;
    private final ConversationParticipantRepository conversationParticipantRepository;
    private final PostCacheService postCacheService;

    public SseBroadcaster(
            ViKidsProperties properties,
            ConversationParticipantRepository conversationParticipantRepository,
            PostCacheService postCacheService
    ) {
        this.properties = properties;
        this.conversationParticipantRepository = conversationParticipantRepository;
        this.postCacheService = postCacheService;
    }

    public SseEmitter connect(SseAuthenticatedPrincipal principal) {
        if (principal == null || principal.userId() == null || principal.roleCode() == null) {
            throw new IllegalArgumentException("Thông tin phiên SSE không hợp lệ");
        }

        UUID userId = principal.userId();
        int maxConnections = resolveMaxConnectionsPerUser();
        SseEmitter emitter = createEmitter(resolveEmitterTimeoutMs());
        SseClientConnection connection = new SseClientConnection(
                userId,
                principal.roleCode(),
                emitter,
                Instant.now()
        );

        // Gắn các callback vòng đời trước khi đăng ký vào map để đóng cửa sổ race vòng đời emitter
        emitter.onCompletion(() -> removeConnection(connection));
        emitter.onTimeout(() -> {
            removeConnection(connection);
            safeComplete(emitter);
        });
        emitter.onError(ex -> removeConnection(connection));

        // Kiểm tra và đăng ký kết nối nguyên tử theo userId để siết cứng tối đa 5 kết nối SSE đồng thời/user (RULE-S04)
        boolean[] rejected = new boolean[1];
        connectionsByUser.compute(userId, (uid, existing) -> {
            if (existing != null && existing.size() >= maxConnections) {
                rejected[0] = true;
                return existing;
            }
            CopyOnWriteArrayList<SseClientConnection> list = existing != null
                    ? existing
                    : new CopyOnWriteArrayList<>();
            list.add(connection);
            lastDisconnectedAtByUser.invalidate(uid);
            return list;
        });

        if (rejected[0]) {
            connection.closed().set(true);
            throw new TooManyRequestsException(
                    "Bạn đã đạt giới hạn tối đa " + maxConnections + " kết nối cập nhật thời gian thực đồng thời. Vui lòng đóng bớt tab cũ rồi thử lại.",
                    MAX_CONNECTIONS_RETRY_AFTER_SECONDS
            );
        }

        // Gửi sự kiện nhẹ xác nhận luồng SSE đã mở để trình duyệt/reverse proxy flush header ngay lập tức
        sendToConnection(connection, EVENT_CONNECTED, new ConnectedSsePayload(OffsetDateTime.now(ZoneOffset.UTC)));
        return emitter;
    }

    // ChatMessageFanOutSink: chỉ gửi dm.message_received tới thành viên có roleCode == USER đang mở SSE (RULE-S01 / RULE-S07)
    @Override
    public void fanOutMessageReceived(List<UUID> eligibleRecipientIds, DmMessageReceivedSsePayload payload) {
        if (payload == null || eligibleRecipientIds == null || eligibleRecipientIds.isEmpty() || connectionsByUser.isEmpty()) {
            return;
        }
        Set<UUID> uniqueRecipients = new LinkedHashSet<>(eligibleRecipientIds);
        for (UUID recipientId : uniqueRecipients) {
            if (recipientId != null) {
                sendToUserWithRole(recipientId, Role.USER.name(), EVENT_DM_MESSAGE_RECEIVED, payload);
            }
        }
    }

    // ModerationRealtimeSink: phát moderation.updated CHỈ cho USER (tác giả với POST/COMMENT; thành viên không bị BLOCKED 2 chiều với DIRECT_MESSAGE)
    @Override
    public void onModerationUpdated(ModerationUpdatedEvent event) {
        if (event == null || event.payload() == null || connectionsByUser.isEmpty()) {
            return;
        }

        if (EntityType.DIRECT_MESSAGE.name().equals(event.payload().entityType())) {
            UUID conversationId = event.conversationId();
            if (conversationId != null) {
                List<UUID> participantIds = conversationParticipantRepository.findUserIdsByConversationId(conversationId);
                if (participantIds == null || participantIds.isEmpty()) {
                    return;
                }
                Set<UUID> blockedWithOwner = event.ownerUserId() != null
                        ? postCacheService.getBlockedUserIds(event.ownerUserId())
                        : Set.of();
                for (UUID participantId : participantIds) {
                    if (participantId != null && !blockedWithOwner.contains(participantId)) {
                        sendToUserWithRole(participantId, Role.USER.name(), EVENT_MODERATION_UPDATED, event.payload());
                    }
                }
                return;
            }
        }

        if (event.ownerUserId() != null) {
            sendToUserWithRole(event.ownerUserId(), Role.USER.name(), EVENT_MODERATION_UPDATED, event.payload());
        }
    }

    // ModerationRealtimeSink: gửi queue.item_updated đầy đủ cho MODERATOR và bản tóm tắt chỉ số tối giản cho ADMIN; tuyệt đối KHÔNG gửi USER (RULE-S01)
    @Override
    public void onQueueItemUpdated(QueueItemUpdatedEvent event) {
        if (event == null || event.payload() == null || connectionsByUser.isEmpty()) {
            return;
        }
        QueueItemUpdatedSsePayload fullPayload = event.payload();
        AdminSystemStatsSummarySsePayload adminSummary = new AdminSystemStatsSummarySsePayload(
                fullPayload.entityType(),
                fullPayload.reviewStatus(),
                fullPayload.riskTier(),
                fullPayload.updatedAt()
        );

        for (CopyOnWriteArrayList<SseClientConnection> userConnections : connectionsByUser.values()) {
            for (SseClientConnection connection : userConnections) {
                if (Role.MODERATOR.name().equals(connection.roleCode())) {
                    sendToConnection(connection, EVENT_QUEUE_ITEM_UPDATED, fullPayload);
                } else if (Role.ADMIN.name().equals(connection.roleCode())) {
                    sendToConnection(connection, EVENT_QUEUE_ITEM_UPDATED, adminSummary);
                }
            }
        }
    }

    // Đích danh 1 MODERATOR khi Auto-Dispatch giao bài (sẵn sàng cho P5-08; tuyệt đối không gửi USER/ADMIN - RULE-S01)
    public void sendQueueItemAssigned(UUID moderatorUserId, QueueItemAssignedSsePayload payload) {
        if (moderatorUserId == null || payload == null) {
            return;
        }
        sendToUserWithRole(moderatorUserId, Role.MODERATOR.name(), EVENT_QUEUE_ITEM_ASSIGNED, payload);
    }

    @Scheduled(fixedDelayString = "${vikids.sse.heartbeat-interval-ms:25000}")
    public void scheduledHeartbeat() {
        if (properties.sse() == null || !properties.sse().heartbeatEnabled()) {
            return;
        }
        sendHeartbeat();
    }

    // Gửi heartbeat định kỳ giữ kết nối qua proxy/di động và chủ động dọn sạch emitter chết khi gặp IOException (RULE-S04)
    public void sendHeartbeat() {
        if (connectionsByUser.isEmpty()) {
            return;
        }
        HeartbeatSsePayload payload = new HeartbeatSsePayload(OffsetDateTime.now(ZoneOffset.UTC));
        for (CopyOnWriteArrayList<SseClientConnection> userConnections : connectionsByUser.values()) {
            for (SseClientConnection connection : userConnections) {
                sendToConnection(connection, EVENT_HEARTBEAT, payload);
            }
        }
    }

    // Đóng ngay lập tức toàn bộ kết nối SSE đang mở của 1 user (dùng khi SUSPENDED hoặc đổi vai trò - RULE-S01 / RULE-S04)
    public int disconnectUser(UUID userId) {
        if (userId == null) {
            return 0;
        }
        List<SseClientConnection> toClose = new ArrayList<>();
        connectionsByUser.computeIfPresent(userId, (uid, existing) -> {
            toClose.addAll(existing);
            lastDisconnectedAtByUser.put(uid, Instant.now());
            return null;
        });

        for (SseClientConnection connection : toClose) {
            connection.closed().set(true);
            safeComplete(connection.emitter());
        }
        return toClose.size();
    }

    public int getActiveConnectionCount(UUID userId) {
        if (userId == null) {
            return 0;
        }
        CopyOnWriteArrayList<SseClientConnection> list = connectionsByUser.get(userId);
        return list == null ? 0 : list.size();
    }

    public boolean hasActiveConnection(UUID userId) {
        return getActiveConnectionCount(userId) > 0;
    }

    public Optional<Instant> getLastDisconnectedAt(UUID userId) {
        if (userId == null || hasActiveConnection(userId)) {
            return Optional.empty();
        }
        return Optional.ofNullable(lastDisconnectedAtByUser.getIfPresent(userId));
    }

    @PreDestroy
    public void shutdownAll() {
        List<UUID> userIds = new ArrayList<>(connectionsByUser.keySet());
        for (UUID userId : userIds) {
            disconnectUser(userId);
        }
    }

    protected SseEmitter createEmitter(long timeoutMs) {
        return new SseEmitter(timeoutMs);
    }

    private void sendToUserWithRole(UUID userId, String requiredRoleCode, String eventName, Object payload) {
        CopyOnWriteArrayList<SseClientConnection> connections = connectionsByUser.get(userId);
        if (connections == null || connections.isEmpty()) {
            return;
        }
        for (SseClientConnection connection : connections) {
            if (requiredRoleCode.equals(connection.roleCode())) {
                sendToConnection(connection, eventName, payload);
            }
        }
    }

    private void sendToConnection(SseClientConnection connection, String eventName, Object payload) {
        if (connection.closed().get()) {
            return;
        }
        boolean broken = false;
        connection.sendLock().lock();
        try {
            if (connection.closed().get()) {
                return;
            }
            connection.emitter().send(
                    SseEmitter.event()
                            .name(eventName)
                            .data(payload, MediaType.APPLICATION_JSON)
            );
        } catch (IOException | IllegalStateException ex) {
            broken = true;
            log.debug("Ngắt và dọn kết nối SSE lỗi ({}) của user {}: {}",
                    connection.connectionId(), connection.userId(), ex.getMessage());
        } catch (Exception ex) {
            broken = true;
            log.warn("Lỗi bất ngờ khi gửi sự kiện SSE {} cho user {}", eventName, connection.userId(), ex);
        } finally {
            connection.sendLock().unlock();
        }

        if (broken) {
            removeConnection(connection);
            safeComplete(connection.emitter());
        }
    }

    private void removeConnection(SseClientConnection connection) {
        if (!connection.closed().compareAndSet(false, true)) {
            return;
        }
        connectionsByUser.computeIfPresent(connection.userId(), (uid, existing) -> {
            existing.remove(connection);
            if (existing.isEmpty()) {
                lastDisconnectedAtByUser.put(uid, Instant.now());
                return null;
            }
            return existing;
        });
    }

    private void safeComplete(SseEmitter emitter) {
        try {
            emitter.complete();
        } catch (Exception ignored) {
            // Emitter có thể đã được đóng trước bởi container hoặc client ngắt kết nối
        }
    }

    private int resolveMaxConnectionsPerUser() {
        if (properties.sse() == null) {
            return 5;
        }
        return Math.max(1, properties.sse().maxConnectionsPerUser());
    }

    private long resolveEmitterTimeoutMs() {
        if (properties.sse() == null) {
            return 1_800_000L;
        }
        return Math.max(0L, properties.sse().emitterTimeoutMs());
    }
}
