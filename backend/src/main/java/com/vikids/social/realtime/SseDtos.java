package com.vikids.social.realtime;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class SseDtos {

    private SseDtos() {}

    // Response chuẩn của POST /api/v1/events/ticket (docs/04 Mục 8)
    public record SseTicketResponse(
            String ticket,
            long expiresInSeconds
    ) {}

    // Thông tin định danh đã xác thực lại live khi tiêu thụ thành công one-time SSE ticket
    public record SseAuthenticatedPrincipal(
            UUID userId,
            String username,
            String roleCode
    ) {}

    // Payload chuẩn của sự kiện SSE "queue.item_assigned" gửi đích danh 1 MODERATOR (sẵn sàng cho P5-08)
    public record QueueItemAssignedSsePayload(
            String entityType,
            UUID entityId,
            int contentRevision,
            String riskTier,
            double priorityScore,
            String reviewStatus,
            OffsetDateTime leaseUntil,
            OffsetDateTime assignedAt
    ) {}

    // Bản tóm tắt chỉ số hệ thống tối giản cho ADMIN khi hàng chờ biến động:
    // tuyệt đối KHÔNG chứa entityId, claimedByReviewerId, nội dung hay thông tin người dùng chi tiết (RULE-S01)
    public record AdminSystemStatsSummarySsePayload(
            String entityType,
            String reviewStatus,
            String riskTier,
            OffsetDateTime updatedAt
    ) {}

    // Payload sự kiện heartbeat định kỳ (25–30s) giữ kết nối qua proxy/di động (RULE-S04)
    public record HeartbeatSsePayload(
            OffsetDateTime timestamp
    ) {}

    // Sự kiện xác nhận luồng SSE đã mở ngay sau khi tiêu thụ ticket thành công
    public record ConnectedSsePayload(
            OffsetDateTime connectedAt
    ) {}
}
