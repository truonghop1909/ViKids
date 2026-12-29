package com.vikids.social.friendship;

import com.vikids.social.auth.dto.AuthDtos.AuthenticatedUser;
import com.vikids.social.common.PageResponse;
import com.vikids.social.common.enums.UserStatus;
import com.vikids.social.common.exception.BadRequestException;
import com.vikids.social.common.exception.ConflictException;
import com.vikids.social.common.exception.ForbiddenException;
import com.vikids.social.common.exception.ResourceNotFoundException;
import com.vikids.social.friendship.FriendshipDtos.FriendListFilter;
import com.vikids.social.friendship.FriendshipDtos.FriendshipItemDto;
import com.vikids.social.friendship.FriendshipDtos.SendFriendRequest;
import com.vikids.social.friendship.FriendshipRepository.FriendshipListProjection;
import com.vikids.social.friendship.FriendshipRepository.TargetUserSummaryProjection;
import com.vikids.social.post.PostCacheService;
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
import java.util.Locale;
import java.util.UUID;

@Service
public class FriendshipService {

    private static final int MAX_PAGE_SIZE = 50;

    private final FriendshipRepository friendshipRepository;
    private final PostCacheService postCacheService;

    public FriendshipService(
            FriendshipRepository friendshipRepository,
            PostCacheService postCacheService
    ) {
        this.friendshipRepository = friendshipRepository;
        this.postCacheService = postCacheService;
    }

    @Transactional(readOnly = true)
    public PageResponse<FriendshipItemDto> listFriendships(
            AuthenticatedUser currentUser,
            String rawStatus,
            int page,
            int size
    ) {
        FriendListFilter filter = parseFilter(rawStatus);
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), MAX_PAGE_SIZE);
        PageRequest pageable = PageRequest.of(safePage - 1, safeSize);
        UUID currentUserId = currentUser.userId();

        Page<FriendshipListProjection> rawPage = switch (filter) {
            case ACCEPTED -> friendshipRepository.findAcceptedFriendships(currentUserId, pageable);
            case PENDING_INCOMING -> friendshipRepository.findPendingIncomingFriendships(currentUserId, pageable);
            case PENDING_OUTGOING -> friendshipRepository.findPendingOutgoingFriendships(currentUserId, pageable);
            case BLOCKED -> friendshipRepository.findBlockedByMeFriendships(currentUserId, pageable);
        };

        String itemStatus = filter.name();
        Page<FriendshipItemDto> mapped = rawPage.map(row -> new FriendshipItemDto(
                new UserSummaryDto(
                        row.getUserId(),
                        row.getUsername(),
                        row.getDisplayName(),
                        row.getAvatarUrl()
                ),
                itemStatus,
                toUtcOffsetDateTime(row.getCreatedAt())
        ));
        return PageResponse.from(mapped);
    }

    @Transactional
    public FriendshipItemDto sendFriendRequest(AuthenticatedUser currentUser, SendFriendRequest request) {
        UUID currentUserId = currentUser.userId();
        UUID targetUserId = request != null ? request.targetUserId() : null;
        FriendshipId pairId = FriendshipId.of(currentUserId, targetUserId);

        TargetUserSummaryProjection target = requireActiveSocialUser(targetUserId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        int inserted = friendshipRepository.insertPendingIfAbsent(
                pairId.getUserLowId(),
                pairId.getUserHighId(),
                currentUserId,
                now
        );
        if (inserted == 1) {
            return new FriendshipItemDto(
                    toUserSummary(target),
                    FriendListFilter.PENDING_OUTGOING.name(),
                    now
            );
        }

        FriendshipEntity existing = friendshipRepository
                .findByPairForUpdate(pairId.getUserLowId(), pairId.getUserHighId())
                .orElse(null);

        // Xử lý ca biên hiếm khi bản ghi cũ vừa bị xóa đúng giữa lệnh INSERT và khóa hàng
        if (existing == null) {
            int retried = friendshipRepository.insertPendingIfAbsent(
                    pairId.getUserLowId(),
                    pairId.getUserHighId(),
                    currentUserId,
                    now
            );
            if (retried == 1) {
                return new FriendshipItemDto(
                        toUserSummary(target),
                        FriendListFilter.PENDING_OUTGOING.name(),
                        now
                );
            }
            existing = friendshipRepository
                    .findByPairForUpdate(pairId.getUserLowId(), pairId.getUserHighId())
                    .orElseThrow(() -> new ConflictException("CONFLICT", "Không thể xử lý yêu cầu kết bạn do xung đột đồng thời"));
        }

        String currentStatus = existing.getStatus();
        if (FriendshipEntity.STATUS_BLOCKED.equals(currentStatus)) {
            // Chặn 2 chiều BLOCKED không cho gửi lời mời kết bạn (không tiết lộ ai là người chặn)
            throw new ForbiddenException("Không thể gửi lời mời kết bạn cho người dùng này");
        }
        if (FriendshipEntity.STATUS_ACCEPTED.equals(currentStatus)) {
            throw new ConflictException("CONFLICT", "Hai người đã là bạn bè");
        }
        if (FriendshipEntity.STATUS_PENDING.equals(currentStatus)) {
            if (currentUserId.equals(existing.getRequesterId())) {
                throw new ConflictException("CONFLICT", "Bạn đã gửi lời mời kết bạn cho người dùng này rồi");
            }
            throw new ConflictException("CONFLICT", "Người dùng này đã gửi lời mời kết bạn cho bạn, vui lòng chấp nhận lời mời");
        }
        throw new ConflictException("CONFLICT", "Trạng thái quan hệ hiện tại không cho phép gửi lời mời kết bạn");
    }

    @Transactional
    public FriendshipItemDto acceptFriendRequest(AuthenticatedUser currentUser, UUID targetUserId) {
        UUID currentUserId = currentUser.userId();
        FriendshipId pairId = FriendshipId.of(currentUserId, targetUserId);

        TargetUserSummaryProjection target = requireActiveSocialUser(targetUserId);

        FriendshipEntity existing = friendshipRepository
                .findByPairForUpdate(pairId.getUserLowId(), pairId.getUserHighId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lời mời kết bạn"));

        String currentStatus = existing.getStatus();
        if (FriendshipEntity.STATUS_BLOCKED.equals(currentStatus)) {
            throw new ForbiddenException("Không thể chấp nhận lời mời kết bạn cho người dùng này");
        }
        if (FriendshipEntity.STATUS_ACCEPTED.equals(currentStatus)) {
            throw new ConflictException("CONFLICT", "Hai người đã là bạn bè");
        }
        if (!FriendshipEntity.STATUS_PENDING.equals(currentStatus)) {
            throw new ResourceNotFoundException("Không tìm thấy lời mời kết bạn");
        }
        // Chỉ người nhận lời mời (requester_id == targetUserId) mới được accept; cấm người gửi tự accept
        if (!targetUserId.equals(existing.getRequesterId())) {
            throw new ForbiddenException("Bạn không thể tự chấp nhận lời mời kết bạn do chính mình gửi");
        }

        existing.setStatus(FriendshipEntity.STATUS_ACCEPTED);
        existing.setUpdatedAt(OffsetDateTime.now(ZoneOffset.UTC));
        friendshipRepository.saveAndFlush(existing);

        evictAfterCommit(currentUserId, targetUserId, true, false);
        return new FriendshipItemDto(
                toUserSummary(target),
                FriendListFilter.ACCEPTED.name(),
                existing.getCreatedAt()
        );
    }

    @Transactional
    public void removeFriendshipOrRequest(AuthenticatedUser currentUser, UUID targetUserId) {
        UUID currentUserId = currentUser.userId();
        FriendshipId pairId = FriendshipId.of(currentUserId, targetUserId);

        FriendshipEntity existing = friendshipRepository
                .findByPairForUpdate(pairId.getUserLowId(), pairId.getUserHighId())
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy quan hệ bạn bè hoặc lời mời kết bạn"));

        if (FriendshipEntity.STATUS_BLOCKED.equals(existing.getStatus())) {
            // Tuyệt đối cấm xóa bản ghi BLOCKED qua DELETE /friends để chống người bị chặn tự gỡ block
            if (currentUserId.equals(existing.getRequesterId())) {
                throw new ForbiddenException("Quan hệ hiện đang ở trạng thái chặn, vui lòng dùng chức năng bỏ chặn");
            }
            throw new ResourceNotFoundException("Không tìm thấy quan hệ bạn bè hoặc lời mời kết bạn");
        }

        boolean wasAccepted = FriendshipEntity.STATUS_ACCEPTED.equals(existing.getStatus());
        int deleted = friendshipRepository.deleteNonBlockedByPair(pairId.getUserLowId(), pairId.getUserHighId());
        if (deleted == 0) {
            throw new ResourceNotFoundException("Không tìm thấy quan hệ bạn bè hoặc lời mời kết bạn");
        }

        if (wasAccepted) {
            evictAfterCommit(currentUserId, targetUserId, true, false);
        }
    }

    @Transactional
    public FriendshipItemDto blockUser(AuthenticatedUser currentUser, UUID targetUserId) {
        UUID currentUserId = currentUser.userId();
        FriendshipId pairId = FriendshipId.of(currentUserId, targetUserId);

        // Chỉ cho phép chặn tài khoản mang vai trò USER tồn tại (cấm chặn MODERATOR/ADMIN - RULE-S01)
        TargetUserSummaryProjection target = requireExistingSocialUser(targetUserId);
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

        int affected = friendshipRepository.upsertBlockPreservingExistingBlocker(
                pairId.getUserLowId(),
                pairId.getUserHighId(),
                currentUserId,
                now
        );

        FriendshipEntity current = friendshipRepository
                .findByPairForUpdate(pairId.getUserLowId(), pairId.getUserHighId())
                .orElse(null);

        // Xử lý ca biên hiếm khi đối phương vừa gỡ block đúng giữa lệnh UPSERT và bước đọc lại
        if (affected == 0 && current == null) {
            affected = friendshipRepository.upsertBlockPreservingExistingBlocker(
                    pairId.getUserLowId(),
                    pairId.getUserHighId(),
                    currentUserId,
                    now
            );
            current = friendshipRepository
                    .findByPairForUpdate(pairId.getUserLowId(), pairId.getUserHighId())
                    .orElse(null);
        }

        if (current == null) {
            throw new ConflictException("CONFLICT", "Không thể cập nhật trạng thái chặn do xung đột đồng thời");
        }

        // Nếu đối phương đã chặn mình trước đó (affected == 0 và requester_id != currentUserId),
        // giữ nguyên requester_id của đối phương và trả 404 để không rò rỉ trạng thái bị chặn
        if (!currentUserId.equals(current.getRequesterId())) {
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }

        evictAfterCommit(currentUserId, targetUserId, true, true);
        return new FriendshipItemDto(
                toUserSummary(target),
                FriendListFilter.BLOCKED.name(),
                current.getCreatedAt()
        );
    }

    @Transactional
    public void unblockUser(AuthenticatedUser currentUser, UUID targetUserId) {
        UUID currentUserId = currentUser.userId();
        FriendshipId pairId = FriendshipId.of(currentUserId, targetUserId);

        // Xóa có điều kiện nguyên tử: chỉ đúng requester_id đang ở trạng thái BLOCKED mới được bỏ chặn
        int deleted = friendshipRepository.deleteBlockedByRequester(
                pairId.getUserLowId(),
                pairId.getUserHighId(),
                currentUserId
        );
        if (deleted == 0) {
            throw new ResourceNotFoundException("Người dùng này không nằm trong danh sách chặn của bạn");
        }

        evictAfterCommit(currentUserId, targetUserId, true, true);
    }

    private TargetUserSummaryProjection requireExistingSocialUser(UUID targetUserId) {
        return friendshipRepository.findSocialUserSummaryById(targetUserId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));
    }

    private TargetUserSummaryProjection requireActiveSocialUser(UUID targetUserId) {
        TargetUserSummaryProjection target = requireExistingSocialUser(targetUserId);
        if (!UserStatus.ACTIVE.name().equals(target.getStatus())) {
            throw new ResourceNotFoundException("Không tìm thấy người dùng");
        }
        return target;
    }

    private static FriendListFilter parseFilter(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return FriendListFilter.ACCEPTED;
        }
        try {
            return FriendListFilter.valueOf(rawStatus.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException(
                    "Tham số status không hợp lệ (chỉ chấp nhận ACCEPTED, PENDING_INCOMING, PENDING_OUTGOING, BLOCKED)"
            );
        }
    }

    private static UserSummaryDto toUserSummary(TargetUserSummaryProjection target) {
        return new UserSummaryDto(
                target.getId(),
                target.getUsername(),
                target.getDisplayName(),
                target.getAvatarUrl()
        );
    }

    private static OffsetDateTime toUtcOffsetDateTime(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }

    // Evict cache cho cả 2 phía sau khi PostgreSQL commit thành công để tránh luồng song song đọc dữ liệu cũ nạp lại cache (RULE-P01)
    private void evictAfterCommit(UUID userA, UUID userB, boolean evictFriends, boolean evictBlocked) {
        Runnable evictAction = () -> {
            if (evictFriends) {
                postCacheService.evictFriendIds(userA);
                postCacheService.evictFriendIds(userB);
            }
            if (evictBlocked) {
                postCacheService.evictBlockedUserIds(userA);
                postCacheService.evictBlockedUserIds(userB);
            }
        };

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
}
