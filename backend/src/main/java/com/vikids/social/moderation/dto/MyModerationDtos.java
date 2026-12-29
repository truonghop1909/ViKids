package com.vikids.social.moderation.dto;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class MyModerationDtos {

    private MyModerationDtos() {}

    public record MyModerationItemResponse(
            String entityType,
            UUID entityId,
            UUID postId,
            UUID groupId,
            UUID conversationId,
            String contentPreview,
            String visibilityStatus,
            String reviewStatus,
            String riskTier,
            boolean canAppeal,
            OffsetDateTime createdAt,
            OffsetDateTime updatedAt
    ) {}
}
