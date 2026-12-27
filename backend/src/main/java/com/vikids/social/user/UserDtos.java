package com.vikids.social.user;

import java.util.List;
import java.util.UUID;

public final class UserDtos {

    private UserDtos() {}

    public record PresetsResponse(
            List<String> avatars,
            List<String> covers,
            List<String> groupAvatars,
            List<String> interests
    ) {}

    public record UserSummaryDto(
            UUID id,
            String username,
            String displayName,
            String avatarUrl
    ) {}

    public record UserProfileResponse(
            UUID id,
            String username,
            String displayName,
            String bio,
            String avatarUrl,
            String coverUrl,
            String gradeLevel,
            String gender,
            List<String> interests,
            String role,
            String status,
            String friendshipStatus
    ) {}
}
