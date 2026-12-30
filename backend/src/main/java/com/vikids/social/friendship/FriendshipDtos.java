package com.vikids.social.friendship;

import com.vikids.social.user.UserDtos.UserSummaryDto;
import jakarta.validation.constraints.NotNull;

import java.time.OffsetDateTime;
import java.util.UUID;

public final class FriendshipDtos {

    private FriendshipDtos() {}

    public enum FriendListFilter {
        ACCEPTED,
        PENDING_INCOMING,
        PENDING_OUTGOING,
        BLOCKED
    }

    public record SendFriendRequest(
            @NotNull(message = "targetUserId không được để trống")
            UUID targetUserId
    ) {}

    public record FriendshipItemDto(
            UserSummaryDto user,
            String status,
            OffsetDateTime createdAt
    ) {}
}
