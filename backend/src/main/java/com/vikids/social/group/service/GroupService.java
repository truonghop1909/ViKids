package com.vikids.social.group.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.vikids.social.audit.AuditService;
import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.common.ProfilePresets;
import com.vikids.social.common.enums.EntityType;
import com.vikids.social.common.enums.GroupMemberStatus;
import com.vikids.social.common.enums.GroupPrivacy;
import com.vikids.social.common.enums.GroupRoleCode;
import com.vikids.social.common.enums.GroupStatus;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ConflictException;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.friendship.FriendshipRepository;
import com.vikids.social.friendship.FriendshipRepository.TargetUserSummaryProjection;
import com.vikids.social.group.dto.GroupDtos.CreateGroupRequest;
import com.vikids.social.group.dto.GroupDtos.GroupMemberResponse;
import com.vikids.social.group.dto.GroupDtos.GroupResponse;
import com.vikids.social.group.dto.GroupDtos.InviteGroupMembersRequest;
import com.vikids.social.group.entity.GroupEntity;
import com.vikids.social.group.entity.GroupMemberEntity;
import com.vikids.social.group.repository.GroupMemberRepository;
import com.vikids.social.group.repository.GroupMemberRepository.GroupMemberCountProjection;
import com.vikids.social.group.repository.GroupMemberRepository.GroupMemberProjection;
import com.vikids.social.group.repository.GroupRepository;
import com.vikids.social.group.security.GroupPermissionGuard;
import com.vikids.social.post.PostCacheService;
import com.vikids.social.post.PostDtos.PostResponse;
import com.vikids.social.post.PostService;
import com.vikids.social.user.UserDtos.UserSummaryDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class GroupService {

    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_GROUP_NAME_LENGTH = 120;
    private static final int MAX_GROUP_DESCRIPTION_LENGTH = 2000;
    private static final int MAX_INVITE_BATCH_SIZE = 50;
    private static final String MEMBERSHIP_NONE = "NONE";

    private final GroupRepository groupRepository;
    private final GroupMemberRepository groupMemberRepository;
    private final GroupPermissionGuard groupPermissionGuard;
    private final FriendshipRepository friendshipRepository;
    private final PostService postService;
    private final PostCacheService postCacheService;
    private final AuditService auditService;

    public GroupService(
            GroupRepository groupRepository,
            GroupMemberRepository groupMemberRepository,
            GroupPermissionGuard groupPermissionGuard,
            FriendshipRepository friendshipRepository,
            PostService postService,
            PostCacheService postCacheService,
            AuditService auditService
    ) {
        this.groupRepository = groupRepository;
        this.groupMemberRepository = groupMemberRepository;
        this.groupPermissionGuard = groupPermissionGuard;
        this.friendshipRepository = friendshipRepository;
        this.postService = postService;
        this.postCacheService = postCacheService;
        this.auditService = auditService;
    }

    // =========================================================================
    // 1. GET /api/v1/groups?q=&filter=all|joined&page=1&size=20
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<GroupResponse> listGroups(
            AuthenticatedUser viewer,
            String q,
            String filter,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        String normalizedFilter = (filter == null || filter.isBlank())
                ? "all"
                : filter.trim().toLowerCase(Locale.ROOT);
        if (!"all".equals(normalizedFilter) && !"joined".equals(normalizedFilter)) {
            throw new BadRequestException("Tham số filter không hợp lệ (chỉ chấp nhận all hoặc joined)");
        }

        // Guest không có danh sách nhóm đã tham gia -> trả trang rỗng an toàn
        if ("joined".equals(normalizedFilter) && viewer == null) {
            return new PageResponse<>(List.of(), safePage, safeSize, 0L, 0, false);
        }

        String trimmedQuery = (q == null || q.isBlank()) ? null : q.trim();
        String likePattern = trimmedQuery != null ? "%" + escapeLikePattern(trimmedQuery) + "%" : null;
        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);

        // Tách nhánh không có q và có q để PostgreSQL Planner dùng tốt GIN idx_groups_name_trgm;
        // luôn ẩn nhóm SUSPENDED / ARCHIVED khỏi khám phá & tìm kiếm (RULE-S02 / RULE-P01)
        Page<GroupEntity> rawPage;
        if ("joined".equals(normalizedFilter)) {
            rawPage = likePattern == null
                    ? groupRepository.findJoinedActiveGroups(viewer.userId(), pageable)
                    : groupRepository.searchJoinedActiveGroupsByName(viewer.userId(), likePattern, pageable);
        } else {
            rawPage = likePattern == null
                    ? groupRepository.findActiveGroups(pageable)
                    : groupRepository.searchActiveGroupsByName(likePattern, pageable);
        }

        List<GroupEntity> groups = rawPage.getContent();
        if (groups.isEmpty()) {
            return new PageResponse<>(
                    List.of(),
                    rawPage.getNumber() + 1,
                    rawPage.getSize(),
                    rawPage.getTotalElements(),
                    rawPage.getTotalPages(),
                    rawPage.hasNext()
            );
        }

        List<UUID> groupIds = groups.stream().map(GroupEntity::getId).toList();

        // Batch đếm thành viên APPROVED & nạp trạng thái tham gia của viewer trong O(1) truy vấn (chống N+1 - RULE-P01)
        Map<UUID, Long> memberCountByGroupId = new HashMap<>(groupIds.size());
        for (GroupMemberCountProjection countRow : groupMemberRepository.countApprovedMembersByGroupIds(groupIds)) {
            memberCountByGroupId.put(countRow.getGroupId(), countRow.getMemberCount());
        }

        Map<UUID, GroupMemberEntity> myMembershipByGroupId = new HashMap<>();
        if (viewer != null) {
            for (GroupMemberEntity member : groupMemberRepository.findByIdGroupIdInAndIdUserId(groupIds, viewer.userId())) {
                myMembershipByGroupId.put(member.getId().getGroupId(), member);
            }
        }

        List<GroupResponse> items = new ArrayList<>(groups.size());
        for (GroupEntity group : groups) {
            long memberCount = memberCountByGroupId.getOrDefault(group.getId(), 0L);
            GroupMemberEntity myMembership = myMembershipByGroupId.get(group.getId());
            items.add(toGroupResponse(group, memberCount, myMembership));
        }

        return new PageResponse<>(
                items,
                rawPage.getNumber() + 1,
                rawPage.getSize(),
                rawPage.getTotalElements(),
                rawPage.getTotalPages(),
                rawPage.hasNext()
        );
    }

    // =========================================================================
    // 2. POST /api/v1/groups
    // =========================================================================

    @Transactional
    public GroupResponse createGroup(AuthenticatedUser currentUser, CreateGroupRequest request) {
        if (request == null) {
            throw new BadRequestException("Dữ liệu tạo nhóm cộng đồng không được để trống");
        }

        String name = validateAndNormalizeName(request.name());
        String description = validateAndNormalizeDescription(request.description());
        String avatarUrl = validateAndNormalizeAvatarUrl(request.avatarUrl());
        GroupPrivacy privacy = parseCreatePrivacy(request.privacy());

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        UUID groupId = UUID.randomUUID();

        GroupEntity group = new GroupEntity(
                groupId,
                name,
                description,
                avatarUrl,
                privacy.name(),
                currentUser.userId(),
                now
        );
        groupRepository.saveAndFlush(group);

        GroupMemberEntity ownerMembership = new GroupMemberEntity(
                groupId,
                currentUser.userId(),
                GroupRoleCode.OWNER.name(),
                GroupMemberStatus.APPROVED.name(),
                now
        );
        groupMemberRepository.saveAndFlush(ownerMembership);

        Map<String, Object> auditDetails = new LinkedHashMap<>();
        auditDetails.put("name", name);
        auditDetails.put("privacy", privacy.name());
        auditService.record(
                EntityType.GROUP.name(),
                groupId,
                0,
                null,
                currentUser.userId(),
                currentUser.roleCode(),
                "GROUP_CREATED",
                "Người dùng tạo nhóm cộng đồng mới",
                null,
                null,
                null,
                auditDetails
        );

        return toGroupResponse(group, 1L, ownerMembership);
    }

    // =========================================================================
    // 3. GET /api/v1/groups/{groupId}
    // =========================================================================

    @Transactional(readOnly = true)
    public GroupResponse getGroupDetail(UUID groupId, AuthenticatedUser viewer) {
        GroupEntity group = groupRepository.findById(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Nhóm ARCHIVED luôn ẩn khỏi Guest và User
        if (GroupStatus.ARCHIVED.name().equals(group.getStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng");
        }

        GroupMemberEntity myMembership = viewer != null
                ? groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, viewer.userId()).orElse(null)
                : null;

        // Nhóm bị SUSPENDED: ẩn hoàn toàn (404) với Guest / thành viên thường / người ngoài;
        // chỉ chủ nhóm có quyền GROUP_APPEAL:CREATE được xem trạng thái SUSPENDED để theo dõi và gửi kháng nghị (docs/04 Mục 6)
        if (GroupStatus.SUSPENDED.name().equals(group.getStatus())) {
            if (viewer == null || !groupPermissionGuard.canAppealGroup(myMembership)) {
                throw new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng");
            }
        }

        long memberCount = groupMemberRepository.countActiveApprovedMembersByGroupId(groupId);
        return toGroupResponse(group, memberCount, myMembership);
    }

    // =========================================================================
    // 4. PATCH /api/v1/groups/{groupId}
    // =========================================================================

    @Transactional
    public GroupResponse updateGroup(
            AuthenticatedUser currentUser,
            UUID groupId,
            JsonNode payload
    ) {
        if (payload == null || !payload.isObject()) {
            throw new BadRequestException("Dữ liệu cập nhật nhóm cộng đồng phải là JSON object hợp lệ");
        }

        GroupEntity group = groupRepository.findByIdForUpdate(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Chặn tuyệt đối thao tác sửa trên nhóm SUSPENDED / ARCHIVED (RULE-S02)
        if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
            throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể chỉnh sửa thông tin");
        }

        // Phân quyền Lớp 3 fail-closed 403 đối chiếu GROUP_INFO:UPDATE trong group_role_permissions (RULE-S01)
        GroupMemberEntity actorMembership =
                groupPermissionGuard.requireCanUpdateGroupInfo(groupId, currentUser.userId());

        String previousName = group.getName();
        String previousDescription = group.getDescription();
        String previousAvatarUrl = group.getAvatarUrl();
        String previousPrivacy = group.getPrivacy();

        if (payload.has("name")) {
            JsonNode nameNode = payload.get("name");
            if (nameNode == null || nameNode.isNull() || !nameNode.isTextual()) {
                throw new BadRequestException("Tên nhóm cộng đồng phải là chuỗi văn bản không được để trống");
            }
            group.setName(validateAndNormalizeName(nameNode.asText()));
        }

        if (payload.has("description")) {
            JsonNode descNode = payload.get("description");
            if (descNode == null || descNode.isNull()) {
                group.setDescription(null);
            } else if (!descNode.isTextual()) {
                throw new BadRequestException("Mô tả nhóm cộng đồng phải là chuỗi văn bản");
            } else {
                group.setDescription(validateAndNormalizeDescription(descNode.asText()));
            }
        }

        if (payload.has("avatarUrl")) {
            JsonNode avatarNode = payload.get("avatarUrl");
            if (avatarNode == null || avatarNode.isNull()) {
                group.setAvatarUrl(null);
            } else if (!avatarNode.isTextual()) {
                throw new BadRequestException("Đường dẫn ảnh đại diện nhóm phải là chuỗi văn bản");
            } else {
                group.setAvatarUrl(validateAndNormalizeAvatarUrl(avatarNode.asText()));
            }
        }

        if (payload.has("privacy")) {
            JsonNode privacyNode = payload.get("privacy");
            if (privacyNode == null || privacyNode.isNull() || !privacyNode.isTextual()) {
                throw new BadRequestException("Chế độ riêng tư (privacy) chỉ chấp nhận PUBLIC hoặc PRIVATE");
            }
            group.setPrivacy(parseRequiredPrivacy(privacyNode.asText()).name());
        }

        boolean nameChanged = !Objects.equals(previousName, group.getName());
        boolean descriptionChanged = !Objects.equals(previousDescription, group.getDescription());
        boolean avatarUrlChanged = !Objects.equals(previousAvatarUrl, group.getAvatarUrl());
        boolean privacyChanged = !Objects.equals(previousPrivacy, group.getPrivacy());
        boolean anyChanged = nameChanged || descriptionChanged || avatarUrlChanged || privacyChanged;

        // Chỉ cập nhật updatedAt và ghi GROUP_UPDATED vào audit_logs khi thực sự có ít nhất một trường thay đổi
        if (anyChanged) {
            OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
            group.setUpdatedAt(now);
            groupRepository.saveAndFlush(group);

            int autoApprovedPendingCount = 0;

            // Đổi PRIVATE -> PUBLIC: tự động duyệt toàn bộ đơn PENDING của tài khoản đang ACTIVE (docs/02 Mục 4.4)
            if (GroupPrivacy.PRIVATE.name().equals(previousPrivacy)
                    && GroupPrivacy.PUBLIC.name().equals(group.getPrivacy())) {
                autoApprovedPendingCount = groupMemberRepository.approveAllPendingByGroupId(groupId, now);
            }

            Map<String, Object> auditDetails = new LinkedHashMap<>();
            auditDetails.put("beforeName", previousName);
            auditDetails.put("afterName", group.getName());
            auditDetails.put("beforePrivacy", previousPrivacy);
            auditDetails.put("afterPrivacy", group.getPrivacy());
            if (autoApprovedPendingCount > 0) {
                auditDetails.put("autoApprovedPendingCount", autoApprovedPendingCount);
            }

            auditService.record(
                    EntityType.GROUP.name(),
                    groupId,
                    0,
                    null,
                    currentUser.userId(),
                    currentUser.roleCode(),
                    "GROUP_UPDATED",
                    "Chủ nhóm cập nhật thông tin nhóm cộng đồng",
                    null,
                    null,
                    null,
                    auditDetails
            );

            // Khi đổi name hoặc privacy (đặc biệt PUBLIC -> PRIVATE): evict toàn bộ cache chi tiết bài viết sau commit
            // để tuyệt đối không sót bài nhóm PRIVATE hay metadata nhóm cũ trong CACHE_POST_DETAILS (RULE-S02 / RULE-P01)
            if (nameChanged || privacyChanged) {
                evictAllPostDetailsAfterCommit();
            }
        }

        long memberCount = groupMemberRepository.countActiveApprovedMembersByGroupId(groupId);
        return toGroupResponse(group, memberCount, actorMembership);
    }

    // =========================================================================
    // 5. POST /api/v1/groups/{groupId}/join
    // =========================================================================

    @Transactional
    public GroupResponse joinGroup(AuthenticatedUser currentUser, UUID groupId) {
        GroupEntity group = groupRepository.findByIdForUpdate(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Chặn tuyệt đối tham gia nhóm đang SUSPENDED hoặc ARCHIVED (RULE-S02)
        if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
            throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể tham gia");
        }

        Optional<GroupMemberEntity> existingOpt =
                groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, currentUser.userId());
        if (existingOpt.isPresent()) {
            GroupMemberEntity existing = existingOpt.get();
            if (GroupMemberStatus.APPROVED.name().equals(existing.getStatus())) {
                throw new ConflictException("CONFLICT", "Bạn đã là thành viên của nhóm cộng đồng này");
            }
            throw new ConflictException("CONFLICT", "Bạn đã gửi yêu cầu tham gia nhóm này và đang chờ duyệt");
        }

        String targetStatus = GroupPrivacy.PUBLIC.name().equals(group.getPrivacy())
                ? GroupMemberStatus.APPROVED.name()
                : GroupMemberStatus.PENDING.name();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        GroupMemberEntity membership = new GroupMemberEntity(
                groupId,
                currentUser.userId(),
                GroupRoleCode.MEMBER.name(),
                targetStatus,
                now
        );
        groupMemberRepository.saveAndFlush(membership);

        long memberCount = groupMemberRepository.countActiveApprovedMembersByGroupId(groupId);
        return toGroupResponse(group, memberCount, membership);
    }

    // =========================================================================
    // 6. DELETE /api/v1/groups/{groupId}/leave
    // =========================================================================

    @Transactional
    public void leaveGroup(AuthenticatedUser currentUser, UUID groupId) {
        // Khóa hàng nhóm FOR UPDATE để tuần tự hóa toàn bộ thao tác ghi (join/approve/leave) trên nhóm
        // và thao tác hoàn toàn O(1) không nạp toàn bộ thành viên vào RAM cho nhóm không giới hạn thành viên (docs/02 Mục 4.4)
        GroupEntity group = groupRepository.findByIdForUpdate(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Chỉ nạp đúng 1 dòng của người gọi bằng khóa chính (group_id, user_id)
        GroupMemberEntity callerMembership = groupMemberRepository
                .findByIdGroupIdAndIdUserId(groupId, currentUser.userId())
                .orElseThrow(() -> new ResourceNotFoundException("Bạn không phải là thành viên của nhóm cộng đồng này"));

        // Cho phép người dùng tự hủy đơn xin tham gia PENDING của chính mình
        if (GroupMemberStatus.PENDING.name().equals(callerMembership.getStatus())) {
            groupMemberRepository.delete(callerMembership);
            groupMemberRepository.flush();
            return;
        }

        if (GroupStatus.ARCHIVED.name().equals(group.getStatus())) {
            throw new ForbiddenException("Nhóm cộng đồng đã được lưu trữ");
        }

        // Nhóm đang SUSPENDED: chốt cứng chặn OWNER hoặc chủ thể có quyền GROUP_APPEAL:CREATE rời đi
        // để kể cả khi GROUP_APPEAL:CREATE bị thu hồi tạm thì chủ nhóm cũng không bỏ nhóm mất chủ thể quản trị/kháng nghị
        if (GroupStatus.SUSPENDED.name().equals(group.getStatus())) {
            if (GroupRoleCode.OWNER.name().equals(callerMembership.getRoleCode())
                    || groupPermissionGuard.canAppealGroup(callerMembership)) {
                throw new ForbiddenException("Nhóm cộng đồng đang bị đình chỉ, chủ nhóm không thể rời nhóm");
            }
            groupMemberRepository.delete(callerMembership);
            groupMemberRepository.flush();
            return;
        }

        // Tách rõ chuyển trạng thái sở hữu (OWNER) khỏi chốt phân quyền GROUP_INFO:UPDATE (đồng bộ với ChatService)
        boolean callerWasOwner = GroupRoleCode.OWNER.name().equals(callerMembership.getRoleCode());

        groupMemberRepository.delete(callerMembership);
        groupMemberRepository.flush();

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        // O(1) — Truy vấn đúng 1 thành viên APPROVED đang ACTIVE tham gia sớm nhất (LIMIT 1 FOR UPDATE)
        Optional<GroupMemberEntity> earliestActiveMemberOpt =
                groupMemberRepository.findEarliestActiveApprovedMemberForUpdate(groupId);

        // Không còn thành viên APPROVED đang ACTIVE nào -> đánh dấu ARCHIVED, dọn sạch đơn PENDING còn sót & evict cache
        if (earliestActiveMemberOpt.isEmpty()) {
            group.setStatus(GroupStatus.ARCHIVED.name());
            group.setUpdatedAt(now);
            groupRepository.saveAndFlush(group);

            int cleanedPending = groupMemberRepository.deleteAllPendingByGroupId(groupId);

            Map<String, Object> auditDetails = new LinkedHashMap<>();
            auditDetails.put("beforeStatus", GroupStatus.ACTIVE.name());
            auditDetails.put("afterStatus", GroupStatus.ARCHIVED.name());
            if (cleanedPending > 0) {
                auditDetails.put("cleanedPendingCount", cleanedPending);
            }
            auditService.record(
                    EntityType.GROUP.name(),
                    groupId,
                    0,
                    null,
                    currentUser.userId(),
                    currentUser.roleCode(),
                    "GROUP_ARCHIVED",
                    "Không còn thành viên đang hoạt động trong nhóm, nhóm chuyển sang trạng thái ARCHIVED",
                    null,
                    null,
                    null,
                    auditDetails
            );

            evictAllPostDetailsAfterCommit();
            return;
        }

        // Chủ nhóm rời đi khi vẫn còn thành viên APPROVED đang ACTIVE và chưa có chủ nhóm ACTIVE khác ->
        // bàn giao OWNER cho đúng bản ghi tham gia sớm nhất vừa khóa (joined_at ASC, user_id ASC)
        if (callerWasOwner && !groupMemberRepository.existsActiveApprovedOwner(groupId)) {
            GroupMemberEntity nextOwner = earliestActiveMemberOpt.get();
            nextOwner.setRoleCode(GroupRoleCode.OWNER.name());
            groupMemberRepository.saveAndFlush(nextOwner);

            Map<String, Object> auditDetails = new LinkedHashMap<>();
            auditDetails.put("previousOwnerId", currentUser.userId().toString());
            auditDetails.put("newOwnerId", nextOwner.getId().getUserId().toString());
            auditService.record(
                    EntityType.GROUP.name(),
                    groupId,
                    0,
                    null,
                    currentUser.userId(),
                    currentUser.roleCode(),
                    "GROUP_OWNER_TRANSFERRED",
                    "Chủ nhóm rời đi, tự động chuyển quyền quản trị nhóm cho thành viên đang hoạt động tham gia sớm nhất",
                    null,
                    null,
                    null,
                    auditDetails
            );
        }
    }

    // =========================================================================
    // 7. GET /api/v1/groups/{groupId}/members?status=APPROVED|PENDING&q=&page=1&size=20
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<GroupMemberResponse> listMembers(
            AuthenticatedUser currentUser,
            UUID groupId,
            String status,
            String q,
            int page,
            int size
    ) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);

        String normalizedStatus = parseMemberStatusFilter(status);

        GroupEntity group = groupRepository.findById(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Không lộ danh sách thành viên của nhóm đang SUSPENDED hoặc ARCHIVED (RULE-S02)
        if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng");
        }

        // Phân quyền Lớp 3 qua GroupPermissionGuard (fail-closed 403 - RULE-S01)
        if (GroupMemberStatus.PENDING.name().equals(normalizedStatus)) {
            groupPermissionGuard.requireCanReadPendingMembers(groupId, currentUser.userId());
        } else if (GroupPrivacy.PRIVATE.name().equals(group.getPrivacy())) {
            groupPermissionGuard.requireCanReadGroupMembers(groupId, currentUser.userId());
        }

        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);
        Page<GroupMemberProjection> rawPage = (q == null || q.isBlank())
                ? groupMemberRepository.findMembersByStatusWithoutQuery(groupId, normalizedStatus, pageable)
                : groupMemberRepository.searchMembersByStatusAndPattern(
                        groupId,
                        normalizedStatus,
                        "%" + escapeLikePattern(q.trim()) + "%",
                        pageable
                );

        Page<GroupMemberResponse> mapped = rawPage.map(row -> new GroupMemberResponse(
                new UserSummaryDto(
                        row.getUserId(),
                        row.getUsername(),
                        row.getDisplayName(),
                        row.getAvatarUrl()
                ),
                row.getRoleCode(),
                row.getStatus(),
                toUtcOffsetDateTime(row.getJoinedAt())
        ));
        return PageResponse.from(mapped);
    }

    // =========================================================================
    // 8. POST /api/v1/groups/{groupId}/members
    // =========================================================================

    @Transactional
    public GroupResponse inviteMembers(
            AuthenticatedUser currentUser,
            UUID groupId,
            InviteGroupMembersRequest request
    ) {
        if (request == null || request.userIds() == null || request.userIds().isEmpty()) {
            throw new BadRequestException("Danh sách bạn bè cần mời không được để trống");
        }
        if (request.userIds().size() > MAX_INVITE_BATCH_SIZE) {
            throw new BadRequestException("Mỗi lượt chỉ được mời tối đa 50 bạn bè vào nhóm cộng đồng");
        }

        Set<UUID> targetUserIds = new LinkedHashSet<>();
        for (UUID uid : request.userIds()) {
            if (uid == null) {
                throw new BadRequestException("Danh sách userIds chứa phần tử null không hợp lệ");
            }
            if (!currentUser.userId().equals(uid)) {
                targetUserIds.add(uid);
            }
        }
        if (targetUserIds.isEmpty()) {
            throw new BadRequestException("Danh sách bạn bè cần mời phải chứa ít nhất một người dùng khác");
        }

        GroupEntity group = groupRepository.findByIdForUpdate(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Chặn tuyệt đối thao tác mời thành viên trên nhóm SUSPENDED / ARCHIVED (RULE-S02)
        if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
            throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể mời thành viên");
        }

        // Phân quyền Lớp 3 fail-closed 403 đối chiếu GROUP_MEMBER:INVITE (RULE-S01)
        GroupMemberEntity actorMembership =
                groupPermissionGuard.requireCanInviteGroupMembers(groupId, currentUser.userId());

        // Batch xác thực toàn bộ người được mời đều là bạn bè ACCEPTED, vai trò USER, ACTIVE và không BLOCKED (chống N+1)
        Set<UUID> validFriends = new HashSet<>(
                friendshipRepository.findActiveAcceptedSocialFriendIdsIn(currentUser.userId(), targetUserIds)
        );
        if (validFriends.size() != targetUserIds.size()) {
            throw new ForbiddenException("Chỉ có thể mời những người dùng đang là bạn bè đã kết bạn và không bị chặn");
        }

        Map<UUID, GroupMemberEntity> existingByUserId = new HashMap<>();
        for (GroupMemberEntity existing : groupMemberRepository.findByIdGroupIdAndIdUserIdIn(groupId, targetUserIds)) {
            existingByUserId.put(existing.getId().getUserId(), existing);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<GroupMemberEntity> toSave = new ArrayList<>();
        for (UUID targetUserId : targetUserIds) {
            GroupMemberEntity existing = existingByUserId.get(targetUserId);
            if (existing == null) {
                toSave.add(new GroupMemberEntity(
                        groupId,
                        targetUserId,
                        GroupRoleCode.MEMBER.name(),
                        GroupMemberStatus.APPROVED.name(),
                        now
                ));
            } else if (GroupMemberStatus.PENDING.name().equals(existing.getStatus())) {
                // Chủ nhóm mời người đang có đơn PENDING -> duyệt thẳng lên APPROVED
                existing.setStatus(GroupMemberStatus.APPROVED.name());
                existing.setJoinedAt(now);
                toSave.add(existing);
            }
            // Nếu đã APPROVED -> bỏ qua idempotent
        }

        if (!toSave.isEmpty()) {
            groupMemberRepository.saveAllAndFlush(toSave);
        }

        long memberCount = groupMemberRepository.countActiveApprovedMembersByGroupId(groupId);
        return toGroupResponse(group, memberCount, actorMembership);
    }

    // =========================================================================
    // 9. POST /api/v1/groups/{groupId}/members/{userId}/approve
    // =========================================================================

    @Transactional
    public GroupMemberResponse approveMember(
            AuthenticatedUser currentUser,
            UUID groupId,
            UUID targetUserId
    ) {
        GroupEntity group = groupRepository.findByIdForUpdate(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Chặn tuyệt đối thao tác duyệt đơn trên nhóm SUSPENDED / ARCHIVED (RULE-S02)
        if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
            throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể duyệt thành viên");
        }

        // Phân quyền Lớp 3 fail-closed 403 đối chiếu GROUP_MEMBER:APPROVE (RULE-S01)
        groupPermissionGuard.requireCanApproveGroupMembers(groupId, currentUser.userId());

        GroupMemberEntity targetMembership = groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy yêu cầu tham gia đang chờ duyệt của người dùng này"));
        if (!GroupMemberStatus.PENDING.name().equals(targetMembership.getStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy yêu cầu tham gia đang chờ duyệt của người dùng này");
        }

        TargetUserSummaryProjection targetUser = friendshipRepository.findSocialUserSummaryById(targetUserId)
                .filter(u -> UserStatus.ACTIVE.name().equals(u.getStatus()))
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng hợp lệ để duyệt vào nhóm"));

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        targetMembership.setStatus(GroupMemberStatus.APPROVED.name());
        targetMembership.setJoinedAt(now);
        groupMemberRepository.saveAndFlush(targetMembership);

        return new GroupMemberResponse(
                new UserSummaryDto(
                        targetUser.getId(),
                        targetUser.getUsername(),
                        targetUser.getDisplayName(),
                        targetUser.getAvatarUrl()
                ),
                targetMembership.getRoleCode(),
                targetMembership.getStatus(),
                targetMembership.getJoinedAt()
        );
    }

    // =========================================================================
    // 10. DELETE /api/v1/groups/{groupId}/members/{userId}
    // =========================================================================

    @Transactional
    public void removeMember(
            AuthenticatedUser currentUser,
            UUID groupId,
            UUID targetUserId
    ) {
        GroupEntity group = groupRepository.findByIdForUpdate(groupId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy nhóm cộng đồng"));

        // Chặn tuyệt đối thao tác gỡ thành viên trên nhóm SUSPENDED / ARCHIVED (RULE-S02)
        if (!GroupStatus.ACTIVE.name().equals(group.getStatus())) {
            throw new ForbiddenException("Nhóm cộng đồng hiện không hoạt động, không thể gỡ thành viên");
        }

        // Phân quyền Lớp 3 fail-closed 403 đối chiếu GROUP_MEMBER:REMOVE (RULE-S01)
        groupPermissionGuard.requireCanRemoveGroupMembers(groupId, currentUser.userId());

        if (currentUser.userId().equals(targetUserId)) {
            throw new BadRequestException("Không thể tự gỡ chính mình qua API này; vui lòng sử dụng API rời nhóm");
        }

        GroupMemberEntity targetMembership = groupMemberRepository.findByIdGroupIdAndIdUserId(groupId, targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy thành viên hoặc yêu cầu tham gia trong nhóm"));

        // Không cho gỡ đồng chủ nhóm khác có cùng quyền GROUP_MEMBER:REMOVE
        if (groupPermissionGuard.hasApprovedPermission(
                targetMembership,
                GroupPermissionGuard.FUNC_GROUP_MEMBER,
                GroupPermissionGuard.CMD_REMOVE
        )) {
            throw new ForbiddenException("Không thể gỡ chủ nhóm khác khỏi nhóm cộng đồng");
        }

        groupMemberRepository.delete(targetMembership);
        groupMemberRepository.flush();
    }

    // =========================================================================
    // 11. GET /api/v1/groups/{groupId}/posts?q=&page=1&size=20
    // =========================================================================

    @Transactional(readOnly = true)
    public PageResponse<PostResponse> listGroupPosts(
            UUID groupId,
            AuthenticatedUser viewer,
            String q,
            int page,
            int size
    ) {
        // PostService.getPostsForActiveGroup tự kiểm tra fail-closed trạng thái ACTIVE và quyền GROUP_POST:READ cho nhóm PRIVATE (defense-in-depth)
        return postService.getPostsForActiveGroup(groupId, viewer, q, page, size);
    }

    // =========================================================================
    // Validation, DTO mapping & cache helpers
    // =========================================================================

    private String validateAndNormalizeName(String rawName) {
        if (rawName == null || rawName.isBlank()) {
            throw new BadRequestException("Tên nhóm cộng đồng không được để trống");
        }
        String trimmed = rawName.trim();
        if (trimmed.length() > MAX_GROUP_NAME_LENGTH) {
            throw new BadRequestException("Tên nhóm cộng đồng không được vượt quá 120 ký tự");
        }
        if (ProfilePresets.containsForbiddenTerms(trimmed)) {
            throw new BadRequestException("Tên nhóm cộng đồng chứa từ ngữ không phù hợp với tiêu chuẩn an toàn ViKids");
        }
        return trimmed;
    }

    private String validateAndNormalizeDescription(String rawDescription) {
        if (rawDescription == null || rawDescription.isBlank()) {
            return null;
        }
        String trimmed = rawDescription.trim();
        if (trimmed.length() > MAX_GROUP_DESCRIPTION_LENGTH) {
            throw new BadRequestException("Mô tả nhóm cộng đồng không được vượt quá 2000 ký tự");
        }
        if (ProfilePresets.containsForbiddenTerms(trimmed)) {
            throw new BadRequestException("Mô tả nhóm cộng đồng chứa từ ngữ không phù hợp với tiêu chuẩn an toàn ViKids");
        }
        return trimmed;
    }

    private String validateAndNormalizeAvatarUrl(String rawAvatarUrl) {
        if (rawAvatarUrl == null || rawAvatarUrl.isBlank()) {
            return null;
        }
        String trimmed = rawAvatarUrl.trim();
        if (!ProfilePresets.isValidGroupAvatar(trimmed)) {
            throw new BadRequestException("Ảnh đại diện nhóm không hợp lệ (chỉ chấp nhận preset an toàn của hệ thống)");
        }
        return trimmed;
    }

    private GroupPrivacy parseCreatePrivacy(String rawPrivacy) {
        if (rawPrivacy == null) {
            return GroupPrivacy.PUBLIC;
        }
        return parseRequiredPrivacy(rawPrivacy);
    }

    private GroupPrivacy parseRequiredPrivacy(String rawPrivacy) {
        if (rawPrivacy == null || rawPrivacy.isBlank()) {
            throw new BadRequestException("Chế độ riêng tư (privacy) chỉ chấp nhận PUBLIC hoặc PRIVATE");
        }
        try {
            return GroupPrivacy.valueOf(rawPrivacy.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("Chế độ riêng tư (privacy) chỉ chấp nhận PUBLIC hoặc PRIVATE");
        }
    }

    private String parseMemberStatusFilter(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return GroupMemberStatus.APPROVED.name();
        }
        String normalized = rawStatus.trim().toUpperCase(Locale.ROOT);
        if (!GroupMemberStatus.APPROVED.name().equals(normalized)
                && !GroupMemberStatus.PENDING.name().equals(normalized)) {
            throw new BadRequestException("Tham số status không hợp lệ (chỉ chấp nhận APPROVED hoặc PENDING)");
        }
        return normalized;
    }

    private GroupResponse toGroupResponse(
            GroupEntity group,
            long memberCount,
            GroupMemberEntity myMembership
    ) {
        String membershipStatus = myMembership != null ? myMembership.getStatus() : MEMBERSHIP_NONE;
        // Chỉ trả myRole (OWNER | MEMBER) khi đã là thành viên APPROVED; Guest / NONE / PENDING luôn trả null
        String myRole = (myMembership != null && GroupMemberStatus.APPROVED.name().equals(myMembership.getStatus()))
                ? myMembership.getRoleCode()
                : null;
        return new GroupResponse(
                group.getId(),
                group.getName(),
                group.getDescription(),
                group.getAvatarUrl(),
                group.getPrivacy(),
                group.getStatus(),
                memberCount,
                membershipStatus,
                myRole,
                group.getCreatedBy(),
                group.getCreatedAt(),
                group.getUpdatedAt()
        );
    }

    private void evictAllPostDetailsAfterCommit() {
        Runnable evictAction = postCacheService::evictAllPostDetails;
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    evictAction.run();
                }
            });
        } else {
            evictAction.run();
        }
    }

    private static OffsetDateTime toUtcOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    private static String escapeLikePattern(String raw) {
        return raw.replace("\\", "\\\\")
                .replace("%", "\\%")
                .replace("_", "\\_");
    }
}
