package com.vikids.social.user;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.auth.repository.UserRoleRepository;
import com.vikids.social.auth.security.PermissionGuard;
import com.vikids.social.common.PageResponse;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.common.enums.FriendshipStatus;
import com.vikids.social.common.enums.Gender;
import com.vikids.social.common.enums.GradeLevel;
import com.vikids.social.common.enums.Role;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.common.exception.UnauthorizedException;
import com.vikids.social.config.CacheConfig;
import com.vikids.social.user.UserDtos.PresetsResponse;
import com.vikids.social.user.UserDtos.UserProfileResponse;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import com.vikids.social.user.UserRepository.FriendshipPairProjection;
import com.vikids.social.user.UserRepository.UserSearchProjection;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class UserService {

    private record PublicProfileSnapshot(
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
            String status
    ) {}

    private final UserRepository userRepository;
    private final ProfileRepository profileRepository;
    private final UserRoleRepository userRoleRepository;
    private final PermissionGuard permissionGuard;
    private final CacheManager cacheManager;

    public UserService(
            UserRepository userRepository,
            ProfileRepository profileRepository,
            UserRoleRepository userRoleRepository,
            PermissionGuard permissionGuard,
            CacheManager cacheManager
    ) {
        this.userRepository = userRepository;
        this.profileRepository = profileRepository;
        this.userRoleRepository = userRoleRepository;
        this.permissionGuard = permissionGuard;
        this.cacheManager = cacheManager;
    }

    public PresetsResponse getPresets() {
        return new PresetsResponse(
                ProfilePresets.AVATARS,
                ProfilePresets.COVERS,
                ProfilePresets.GROUP_AVATARS,
                ProfilePresets.INTERESTS
        );
    }

    @Transactional
    public UserProfileResponse updateMyProfile(AuthenticatedUser currentUser, JsonNode payload) {
        if (payload == null || !payload.isObject()) {
            throw new BadRequestException("Dữ liệu cập nhật hồ sơ phải là JSON object hợp lệ");
        }

        UserEntity user = userRepository.findById(currentUser.userId())
                .orElseThrow(() -> new UnauthorizedException("Phiên đăng nhập không hợp lệ"));
        ProfileEntity profile = profileRepository.findById(user.getId())
                .orElseGet(() -> new ProfileEntity(user, null, OffsetDateTime.now(ZoneOffset.UTC)));

        // Quy ước partial update: trường không gửi giữ nguyên, gửi null xóa cột nullable (docs/04)
        if (payload.has("displayName")) {
            String displayName = parseNullableString(payload.get("displayName"), "displayName", 100);
            if (displayName != null && ProfilePresets.containsForbiddenTerms(displayName)) {
                throw new BadRequestException("Tên hiển thị chứa từ ngữ không phù hợp");
            }
            profile.setDisplayName(displayName);
        }

        if (payload.has("bio")) {
            String bio = parseNullableString(payload.get("bio"), "bio", 500);
            if (bio != null && ProfilePresets.containsForbiddenTerms(bio)) {
                throw new BadRequestException("Giới thiệu bản thân chứa từ ngữ không phù hợp");
            }
            profile.setBio(bio);
        }

        if (payload.has("avatarUrl")) {
            String avatarUrl = parseNullableString(payload.get("avatarUrl"), "avatarUrl", 500);
            if (avatarUrl != null && !ProfilePresets.isValidAvatar(avatarUrl)) {
                throw new BadRequestException("Ảnh đại diện phải thuộc danh mục preset an toàn của hệ thống");
            }
            profile.setAvatarUrl(avatarUrl);
        }

        if (payload.has("coverUrl")) {
            String coverUrl = parseNullableString(payload.get("coverUrl"), "coverUrl", 500);
            if (coverUrl != null && !ProfilePresets.isValidCover(coverUrl)) {
                throw new BadRequestException("Ảnh bìa phải thuộc danh mục preset an toàn của hệ thống");
            }
            profile.setCoverUrl(coverUrl);
        }

        if (payload.has("gradeLevel")) {
            String gradeLevel = parseNullableString(payload.get("gradeLevel"), "gradeLevel", 20);
            if (gradeLevel != null) {
                try {
                    gradeLevel = GradeLevel.valueOf(gradeLevel.toUpperCase(Locale.ROOT)).name();
                } catch (IllegalArgumentException ex) {
                    throw new BadRequestException("Cấp học không hợp lệ (chỉ nhận PRIMARY, SECONDARY, HIGH_SCHOOL, UNIVERSITY)");
                }
            }
            profile.setGradeLevel(gradeLevel);
        }

        if (payload.has("gender")) {
            String gender = parseNullableString(payload.get("gender"), "gender", 20);
            if (gender != null) {
                try {
                    gender = Gender.valueOf(gender.toUpperCase(Locale.ROOT)).name();
                } catch (IllegalArgumentException ex) {
                    throw new BadRequestException("Giới tính không hợp lệ (chỉ nhận UNSPECIFIED, MALE, FEMALE)");
                }
            }
            profile.setGender(gender);
        }

        if (payload.has("interests")) {
            List<String> validatedInterests = parseInterests(payload.get("interests"));
            profile.setInterests(validatedInterests);
        }

        profile.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        profileRepository.save(profile);

        // Evict cache hồ sơ ngay lập tức sau khi cập nhật (RULE-P01)
        evictPublicProfileCache(user.getUsername());

        return new UserProfileResponse(
                user.getId(),
                user.getUsername(),
                profile.getDisplayName(),
                profile.getBio(),
                profile.getAvatarUrl(),
                profile.getCoverUrl(),
                profile.getGradeLevel(),
                profile.getGender(),
                List.copyOf(profile.getInterests()),
                currentUser.roleCode(),
                user.getStatus(),
                FriendshipStatus.SELF.name()
        );
    }

    @Transactional(readOnly = true)
    public PageResponse<UserSummaryDto> searchUsers(AuthenticatedUser currentUser, String q, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 50);

        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);
        Page<UserSearchProjection> rawPage = (q == null || q.isBlank())
                ? userRepository.searchActiveUsersWithoutQuery(currentUser.userId(), pageable)
                : userRepository.searchActiveUsersByPattern(
                        currentUser.userId(),
                        "%" + escapeLikePattern(q.trim()) + "%",
                        pageable
                );
        Page<UserSummaryDto> results = rawPage.map(
                row -> new UserSummaryDto(row.getId(), row.getUsername(), row.getDisplayName(), row.getAvatarUrl())
        );
        return PageResponse.from(results);
    }

    @Transactional(readOnly = true)
    public UserProfileResponse getPublicProfile(String username, AuthenticatedUser viewer) {
        // Strict Role Separation (RULE-S01): Guest được xem hồ sơ công khai; người dùng đã đăng nhập
        // phải có vai trò USER và quyền PROFILE:READ trong bảng permissions (fail-closed, MODERATOR/ADMIN nhận 403)
        if (viewer != null && !permissionGuard.hasRoleAndPermission(Role.USER.name(), "PROFILE", "READ")) {
            throw new ForbiddenException("Vai trò hiện tại không có quyền xem hồ sơ mạng xã hội");
        }

        if (username == null || username.isBlank()) {
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }

        PublicProfileSnapshot snapshot = getOrLoadPublicProfile(username.trim());
        if (snapshot == null) {
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }

        String friendshipStatus = null;
        if (viewer != null) {
            if (viewer.userId().equals(snapshot.id())) {
                friendshipStatus = FriendshipStatus.SELF.name();
            } else {
                Optional<FriendshipPairProjection> pairOpt =
                        userRepository.findFriendshipPair(viewer.userId(), snapshot.id());
                if (pairOpt.isEmpty()) {
                    friendshipStatus = FriendshipStatus.NONE.name();
                } else {
                    FriendshipPairProjection pair = pairOpt.get();
                    // Bảo vệ quyền riêng tư 2 chiều: bị chặn hoặc đã chặn đều trả 404 (docs/04)
                    if ("BLOCKED".equals(pair.getStatus())) {
                        throw new ResourceNotFoundException("Không tìm thấy người dùng");
                    } else if ("ACCEPTED".equals(pair.getStatus())) {
                        friendshipStatus = FriendshipStatus.ACCEPTED.name();
                    } else if ("PENDING".equals(pair.getStatus())) {
                        friendshipStatus = viewer.userId().equals(pair.getRequesterId())
                                ? FriendshipStatus.PENDING_OUTGOING.name()
                                : FriendshipStatus.PENDING_INCOMING.name();
                    } else {
                        friendshipStatus = FriendshipStatus.NONE.name();
                    }
                }
            }
        }

        return new UserProfileResponse(
                snapshot.id(),
                snapshot.username(),
                snapshot.displayName(),
                snapshot.bio(),
                snapshot.avatarUrl(),
                snapshot.coverUrl(),
                snapshot.gradeLevel(),
                snapshot.gender(),
                snapshot.interests(),
                snapshot.role(),
                snapshot.status(),
                friendshipStatus
        );
    }

    public void evictPublicProfileCache(String username) {
        if (username == null || username.isBlank()) {
            return;
        }
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_USER_PROFILES);
        if (cache != null) {
            cache.evict(username.toLowerCase(Locale.ROOT));
        }
    }

    private PublicProfileSnapshot getOrLoadPublicProfile(String username) {
        String cacheKey = username.toLowerCase(Locale.ROOT);
        Cache cache = cacheManager.getCache(CacheConfig.CACHE_USER_PROFILES);
        if (cache != null) {
            PublicProfileSnapshot cached = cache.get(cacheKey, PublicProfileSnapshot.class);
            if (cached != null) {
                return cached;
            }
        }

        Optional<UserEntity> userOpt = userRepository.findByUsernameIgnoreCase(username);
        if (userOpt.isEmpty()) {
            return null;
        }
        UserEntity user = userOpt.get();
        if (!UserStatus.ACTIVE.name().equals(user.getStatus())) {
            return null;
        }
        List<String> roles = userRoleRepository.findRoleCodesByUserId(user.getId());
        if (roles.size() != 1 || !Role.USER.name().equals(roles.getFirst())) {
            return null;
        }

        ProfileEntity profile = profileRepository.findById(user.getId()).orElse(null);
        PublicProfileSnapshot snapshot = new PublicProfileSnapshot(
                user.getId(),
                user.getUsername(),
                profile != null ? profile.getDisplayName() : null,
                profile != null ? profile.getBio() : null,
                profile != null ? profile.getAvatarUrl() : null,
                profile != null ? profile.getCoverUrl() : null,
                profile != null ? profile.getGradeLevel() : null,
                profile != null ? profile.getGender() : null,
                profile != null && profile.getInterests() != null ? List.copyOf(profile.getInterests()) : List.of(),
                Role.USER.name(),
                user.getStatus()
        );

        if (cache != null) {
            cache.put(cacheKey, snapshot);
        }
        return snapshot;
    }

    private String parseNullableString(JsonNode node, String fieldName, int maxLength) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isTextual()) {
            throw new BadRequestException(fieldName + ": phải là chuỗi ký tự");
        }
        String value = node.asText().trim();
        if (value.isEmpty()) {
            throw new BadRequestException(fieldName + ": không được để trống hoặc chỉ chứa khoảng trắng (gửi null để xóa)");
        }
        if (value.length() > maxLength) {
            throw new BadRequestException(fieldName + ": không được vượt quá " + maxLength + " ký tự");
        }
        return value;
    }

    private List<String> parseInterests(JsonNode node) {
        if (node == null || node.isNull()) {
            return List.of();
        }
        if (!node.isArray()) {
            throw new BadRequestException("interests: phải là danh sách mã sở thích");
        }
        Set<String> unique = new LinkedHashSet<>();
        for (JsonNode item : node) {
            if (!item.isTextual()) {
                throw new BadRequestException("interests: mỗi phần tử phải là chuỗi mã sở thích hợp lệ");
            }
            String code = item.asText().trim().toUpperCase(Locale.ROOT);
            if (!ProfilePresets.isValidInterest(code)) {
                throw new BadRequestException("interests: mã sở thích '" + code + "' không thuộc danh mục cho phép");
            }
            unique.add(code);
            if (unique.size() > ProfilePresets.MAX_INTERESTS) {
                throw new BadRequestException("interests: chỉ được chọn tối đa " + ProfilePresets.MAX_INTERESTS + " sở thích");
            }
        }
        return new ArrayList<>(unique);
    }

    private String escapeLikePattern(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
