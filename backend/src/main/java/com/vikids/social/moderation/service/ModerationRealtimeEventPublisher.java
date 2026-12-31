package com.vikids.social.moderation.service;

import com.vikids.social.config.AsyncSchedulingConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

// Phát sự kiện realtime kiểm duyệt (moderation.updated & queue.item_updated theo docs/04 Mục 8)
// và xử lý bất đồng bộ NGOÀI @Transactional chính (@Async + AFTER_COMMIT) để P3-06 nối SseBroadcaster (RULE-P01)
@Component
public class ModerationRealtimeEventPublisher {

    private static final Logger log = LoggerFactory.getLogger(ModerationRealtimeEventPublisher.class);

    // Payload JSON chuẩn docs/04 Mục 8 cho sự kiện SSE moderation.updated (đúng 8 trường, không rò rỉ priorityScore nội bộ)
    public record ModerationUpdatedSsePayload(
            String entityType,
            UUID entityId,
            UUID conversationId,
            int contentRevision,
            String visibilityStatus,
            String reviewStatus,
            String riskTier,
            OffsetDateTime updatedAt
    ) {}

    // Payload JSON chuẩn docs/04 Mục 8 cho sự kiện SSE queue.item_updated
    public record QueueItemUpdatedSsePayload(
            String entityType,
            UUID entityId,
            String reviewStatus,
            String riskTier,
            double priorityScore,
            UUID claimedByReviewerId,
            OffsetDateTime updatedAt
    ) {}

    public record ModerationUpdatedEvent(
            UUID ownerUserId,
            UUID conversationId,
            ModerationUpdatedSsePayload payload
    ) {}

    public record QueueItemUpdatedEvent(
            QueueItemUpdatedSsePayload payload
    ) {}

    // Cổng cắm nhẹ để P3-06 (SseBroadcaster) đăng ký bean đẩy SSE thật tới tác giả / thành viên chat / Moderator
    public interface ModerationRealtimeSink {
        void onModerationUpdated(ModerationUpdatedEvent event);

        void onQueueItemUpdated(QueueItemUpdatedEvent event);
    }

    private final ApplicationEventPublisher eventPublisher;
    private final ObjectProvider<ModerationRealtimeSink> realtimeSinkProvider;

    public ModerationRealtimeEventPublisher(
            ApplicationEventPublisher eventPublisher,
            ObjectProvider<ModerationRealtimeSink> realtimeSinkProvider
    ) {
        this.eventPublisher = eventPublisher;
        this.realtimeSinkProvider = realtimeSinkProvider;
    }

    public void publishModerationUpdated(
            UUID ownerUserId,
            UUID conversationId,
            ModerationUpdatedSsePayload payload
    ) {
        if (payload == null) {
            return;
        }
        eventPublisher.publishEvent(new ModerationUpdatedEvent(ownerUserId, conversationId, payload));
    }

    public void publishQueueItemUpdated(QueueItemUpdatedSsePayload payload) {
        if (payload == null) {
            return;
        }
        eventPublisher.publishEvent(new QueueItemUpdatedEvent(payload));
    }

    @Async(AsyncSchedulingConfig.MODERATION_EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleModerationUpdated(ModerationUpdatedEvent event) {
        if (event == null || event.payload() == null) {
            return;
        }
        List<ModerationRealtimeSink> sinks = realtimeSinkProvider.orderedStream().toList();
        if (sinks.isEmpty()) {
            log.debug(
                    "Prepared moderation.updated async dispatch: entityType={}, entityId={}, visibility={}, review={}, riskTier={}",
                    event.payload().entityType(),
                    event.payload().entityId(),
                    event.payload().visibilityStatus(),
                    event.payload().reviewStatus(),
                    event.payload().riskTier()
            );
            return;
        }
        for (ModerationRealtimeSink sink : sinks) {
            try {
                sink.onModerationUpdated(event);
            } catch (Exception ex) {
                log.warn(
                        "Failed async moderation.updated dispatch via {} for {}:{}",
                        sink.getClass().getSimpleName(),
                        event.payload().entityType(),
                        event.payload().entityId(),
                        ex
                );
            }
        }
    }

    @Async(AsyncSchedulingConfig.MODERATION_EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void handleQueueItemUpdated(QueueItemUpdatedEvent event) {
        if (event == null || event.payload() == null) {
            return;
        }
        List<ModerationRealtimeSink> sinks = realtimeSinkProvider.orderedStream().toList();
        if (sinks.isEmpty()) {
            log.debug(
                    "Prepared queue.item_updated async dispatch: entityType={}, entityId={}, review={}, riskTier={}, priorityScore={}",
                    event.payload().entityType(),
                    event.payload().entityId(),
                    event.payload().reviewStatus(),
                    event.payload().riskTier(),
                    event.payload().priorityScore()
            );
            return;
        }
        for (ModerationRealtimeSink sink : sinks) {
            try {
                sink.onQueueItemUpdated(event);
            } catch (Exception ex) {
                log.warn(
                        "Failed async queue.item_updated dispatch via {} for {}:{}",
                        sink.getClass().getSimpleName(),
                        event.payload().entityType(),
                        event.payload().entityId(),
                        ex
                );
            }
        }
    }
}
