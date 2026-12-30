package com.vikids.social.friendship;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

public interface FriendshipRepository extends JpaRepository<FriendshipEntity, FriendshipId> {

    // DTO Projection chống N+1: chỉ nạp 4 cột tóm tắt (id, username, display_name, avatar_url) cùng trạng thái quan hệ;
    // tuyệt đối không nạp profiles.interests JSONB, bio hay cover_url (RULE-P01)
    interface FriendshipListProjection {
        UUID getUserId();

        String getUsername();

        String getDisplayName();

        String getAvatarUrl();

        UUID getRequesterId();

        String getStatus();

        Instant getCreatedAt();
    }

    interface TargetUserSummaryProjection {
        UUID getId();

        String getUsername();

        String getDisplayName();

        String getAvatarUrl();

        String getStatus();
    }

    // Khóa hàng mức giao dịch theo PK cặp chuẩn hóa (user_low_id, user_high_id) để tuần tự hóa thao tác đồng thời
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM FriendshipEntity f WHERE f.id.userLowId = :lowId AND f.id.userHighId = :highId")
    Optional<FriendshipEntity> findByPairForUpdate(
            @Param("lowId") UUID lowId,
            @Param("highId") UUID highId
    );

    // Chèn lời mời PENDING nguyên tử theo PK cặp, tránh race condition khi 2 bên gửi lời mời cùng lúc
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    INSERT INTO friendships (user_low_id, user_high_id, requester_id, status, created_at, updated_at)
                    VALUES (:lowId, :highId, :requesterId, 'PENDING', :now, :now)
                    ON CONFLICT (user_low_id, user_high_id) DO NOTHING
                    """,
            nativeQuery = true
    )
    int insertPendingIfAbsent(
            @Param("lowId") UUID lowId,
            @Param("highId") UUID highId,
            @Param("requesterId") UUID requesterId,
            @Param("now") OffsetDateTime now
    );

    // UPSERT nguyên tử theo PK cặp sang BLOCKED nhưng KHÔNG ghi đè requester_id nếu đã BLOCKED trước đó
    // (chống kịch bản A ghi đè block của B rồi tự gọi DELETE /block để gỡ chặn)
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    INSERT INTO friendships (user_low_id, user_high_id, requester_id, status, created_at, updated_at)
                    VALUES (:lowId, :highId, :requesterId, 'BLOCKED', :now, :now)
                    ON CONFLICT (user_low_id, user_high_id) DO UPDATE
                    SET requester_id = EXCLUDED.requester_id,
                        status       = 'BLOCKED',
                        updated_at   = EXCLUDED.updated_at
                    WHERE friendships.status <> 'BLOCKED'
                    """,
            nativeQuery = true
    )
    int upsertBlockPreservingExistingBlocker(
            @Param("lowId") UUID lowId,
            @Param("highId") UUID highId,
            @Param("requesterId") UUID requesterId,
            @Param("now") OffsetDateTime now
    );

    // Bảo vệ tầng SQL: tuyệt đối chỉ xóa bản ghi PENDING/ACCEPTED, không bao giờ xóa bản ghi BLOCKED
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    DELETE FROM friendships
                    WHERE user_low_id = :lowId
                      AND user_high_id = :highId
                      AND status IN ('PENDING', 'ACCEPTED')
                    """,
            nativeQuery = true
    )
    int deleteNonBlockedByPair(
            @Param("lowId") UUID lowId,
            @Param("highId") UUID highId
    );

    // Chỉ cho phép đúng người đã thực hiện chặn (requester_id = currentUserId) gỡ bản ghi BLOCKED
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(
            value = """
                    DELETE FROM friendships
                    WHERE user_low_id = :lowId
                      AND user_high_id = :highId
                      AND status = 'BLOCKED'
                      AND requester_id = :requesterId
                    """,
            nativeQuery = true
    )
    int deleteBlockedByRequester(
            @Param("lowId") UUID lowId,
            @Param("highId") UUID highId,
            @Param("requesterId") UUID requesterId
    );

    // Nạp tóm tắt 1 tài khoản mang đúng vai trò duy nhất USER (loại trừ MODERATOR/ADMIN - RULE-S01) trong 1 truy vấn
    @Query(
            value = """
                    SELECT u.id AS id,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           u.status AS status
                    FROM users u
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE u.id = :targetUserId
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    """,
            nativeQuery = true
    )
    Optional<TargetUserSummaryProjection> findSocialUserSummaryById(@Param("targetUserId") UUID targetUserId);

    // Tách 2 nhánh UNION ALL để PostgreSQL khai thác trực tiếp idx_friendships_low_status & idx_friendships_high_status
    @Query(
            value = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'ACCEPTED'
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'ACCEPTED'
                    )
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           r.requester_id AS requesterId,
                           r.status AS status,
                           r.created_at AS createdAt
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    ORDER BY r.updated_at DESC, u.id ASC
                    """,
            countQuery = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'ACCEPTED'
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'ACCEPTED'
                    )
                    SELECT COUNT(*)
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    WHERE u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    """,
            nativeQuery = true
    )
    Page<FriendshipListProjection> findAcceptedFriendships(
            @Param("currentUserId") UUID currentUserId,
            Pageable pageable
    );

    @Query(
            value = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id <> :currentUserId
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id <> :currentUserId
                    )
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           r.requester_id AS requesterId,
                           r.status AS status,
                           r.created_at AS createdAt
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    ORDER BY r.updated_at DESC, u.id ASC
                    """,
            countQuery = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id <> :currentUserId
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id <> :currentUserId
                    )
                    SELECT COUNT(*)
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    WHERE u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    """,
            nativeQuery = true
    )
    Page<FriendshipListProjection> findPendingIncomingFriendships(
            @Param("currentUserId") UUID currentUserId,
            Pageable pageable
    );

    @Query(
            value = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id = :currentUserId
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id = :currentUserId
                    )
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           r.requester_id AS requesterId,
                           r.status AS status,
                           r.created_at AS createdAt
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    ORDER BY r.updated_at DESC, u.id ASC
                    """,
            countQuery = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id = :currentUserId
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'PENDING'
                          AND f.requester_id = :currentUserId
                    )
                    SELECT COUNT(*)
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    WHERE u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    """,
            nativeQuery = true
    )
    Page<FriendshipListProjection> findPendingOutgoingFriendships(
            @Param("currentUserId") UUID currentUserId,
            Pageable pageable
    );

    // Chỉ trả những người do chính currentUserId chặn (requester_id = currentUserId), tuyệt đối không lộ người đã chặn mình;
    // giữ nguyên người đã chặn dù tài khoản đó sau này bị SUSPENDED để người dùng vẫn quản lý/bỏ chặn được
    @Query(
            value = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'BLOCKED'
                          AND f.requester_id = :currentUserId
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id,
                               f.requester_id AS requester_id,
                               f.status AS status,
                               f.created_at AS created_at,
                               f.updated_at AS updated_at
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'BLOCKED'
                          AND f.requester_id = :currentUserId
                    )
                    SELECT u.id AS userId,
                           u.username AS username,
                           p.display_name AS displayName,
                           p.avatar_url AS avatarUrl,
                           r.requester_id AS requesterId,
                           r.status AS status,
                           r.created_at AS createdAt
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    LEFT JOIN profiles p ON p.user_id = u.id
                    WHERE NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    ORDER BY r.updated_at DESC, u.id ASC
                    """,
            countQuery = """
                    WITH related AS (
                        SELECT f.user_high_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_low_id = :currentUserId
                          AND f.status = 'BLOCKED'
                          AND f.requester_id = :currentUserId
                        UNION ALL
                        SELECT f.user_low_id AS other_user_id
                        FROM friendships f
                        WHERE f.user_high_id = :currentUserId
                          AND f.status = 'BLOCKED'
                          AND f.requester_id = :currentUserId
                    )
                    SELECT COUNT(*)
                    FROM related r
                    JOIN users u ON u.id = r.other_user_id
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    WHERE NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    """,
            nativeQuery = true
    )
    Page<FriendshipListProjection> findBlockedByMeFriendships(
            @Param("currentUserId") UUID currentUserId,
            Pageable pageable
    );

    // Batch kiểm tra tập bạn bè ACCEPTED đang ACTIVE và mang đúng vai trò duy nhất USER (chống N+1 khi mời tối đa 50 người vào nhóm chat - RULE-S07 / RULE-P01)
    @Query(
            value = """
                    SELECT u.id
                    FROM users u
                    JOIN user_roles ur ON ur.user_id = u.id AND ur.role_code = 'USER'
                    JOIN friendships f
                      ON f.status = 'ACCEPTED'
                     AND f.user_low_id = LEAST(:currentUserId, u.id)
                     AND f.user_high_id = GREATEST(:currentUserId, u.id)
                    WHERE u.id IN (:targetUserIds)
                      AND u.status = 'ACTIVE'
                      AND NOT EXISTS (
                            SELECT 1
                            FROM user_roles ur_other
                            WHERE ur_other.user_id = u.id
                              AND ur_other.role_code <> 'USER'
                          )
                    """,
            nativeQuery = true
    )
    java.util.List<UUID> findActiveAcceptedSocialFriendIdsIn(
            @Param("currentUserId") UUID currentUserId,
            @Param("targetUserIds") java.util.Collection<UUID> targetUserIds
    );
}
