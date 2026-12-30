package com.vikids.social.chat.service;

import com.vikids.social.chat.dto.ChatDtos.DmMessageCreatedEvent;
import com.vikids.social.chat.dto.ChatDtos.DmMessageReceivedSsePayload;
import com.vikids.social.config.AsyncSchedulingConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.List;
import java.util.UUID;

// Chạy bất đồng bộ trên thread pool riêng ("chatEventExecutor") hoàn toàn NGOÀI @Transactional chính (AFTER_COMMIT)
// để fan-out SSE dm.message_received tới thành viên phòng chat đang online trừ người gửi và người đã BLOCKED 2 chiều (RULE-S07 / RULE-P01)
@Component
public class ChatRealtimeDispatcher {

    private static final Logger log = LoggerFactory.getLogger(ChatRealtimeDispatcher.class);

    // Cổng cắm nhẹ để P3-06 (SseEmitterRegistry / SseBroadcaster) đăng ký bean fan-out thật mà không cần sửa lại ChatService
    @FunctionalInterface
    public interface ChatMessageFanOutSink {
        void fanOutMessageReceived(List<UUID> eligibleRecipientIds, DmMessageReceivedSsePayload payload);
    }

    private final ObjectProvider<ChatMessageFanOutSink> fanOutSinkProvider;

    public ChatRealtimeDispatcher(ObjectProvider<ChatMessageFanOutSink> fanOutSinkProvider) {
        this.fanOutSinkProvider = fanOutSinkProvider;
    }

    @Async(AsyncSchedulingConfig.CHAT_EVENT_EXECUTOR)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onDmMessageCreated(DmMessageCreatedEvent event) {
        if (event == null
                || event.payload() == null
                || event.recipientIds() == null
                || event.recipientIds().isEmpty()) {
            return;
        }
        try {
            ChatMessageFanOutSink sink = fanOutSinkProvider.getIfAvailable();
            if (sink != null) {
                sink.fanOutMessageReceived(event.recipientIds(), event.payload());
            } else {
                // TODO(P3-06): Nối SseEmitterRegistry / SseBroadcaster triển khai ChatMessageFanOutSink để chỉ đẩy tới các userId đang mở SSE
                log.debug(
                        "Prepared dm.message_received async dispatch for conversationId={}, messageId={}, eligibleRecipients={}",
                        event.payload().conversationId(),
                        event.payload().id(),
                        event.recipientIds().size()
                );
            }
        } catch (Exception ex) {
            log.warn(
                    "Failed async realtime dispatch for conversationId={}, messageId={}",
                    event.payload().conversationId(),
                    event.payload().id(),
                    ex
            );
        }
    }
}
